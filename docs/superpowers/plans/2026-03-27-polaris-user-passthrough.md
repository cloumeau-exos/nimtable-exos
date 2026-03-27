# Polaris User Passthrough Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace Nimtable's internal auth system with Polaris-driven authorization by forwarding Azure AD tokens through to Polaris.

**Architecture:** OAuth2 proxy handles Azure AD authentication. Next.js middleware extracts the user's Azure AD token from proxy headers and forwards it to the Java backend. The backend passes this token to Polaris for all catalog API calls. A new `/api/me` endpoint uses nimtable-service credentials to resolve the user's Polaris roles via the Management API.

**Tech Stack:** Next.js (TypeScript), Java/Jetty (backend), Polaris REST API, Azure AD OIDC, OAuth2 Proxy

---

## File Structure

### Files to Create
- `src/contexts/user-context.tsx` — New user context (replaces auth-context)
- `src/app/api/me/route.ts` — Next.js API route proxying to backend `/api/me`
- `backend/src/main/java/io/nimtable/MeServlet.java` — `/api/me` endpoint (Polaris Management API)
- `backend/src/main/java/io/nimtable/PolarisManagementClient.java` — HTTP client for Polaris Management API

### Files to Modify
- `src/middleware.ts` — Replace JWT auth with OAuth2 proxy token forwarding
- `src/app/layout.tsx` — Swap AuthProvider for UserProvider
- `src/components/layouts/dashboard-layout.tsx` — Use new user context, remove Users link
- `src/app/settings/account/page.tsx` — Rewrite to show Polaris roles (read-only)
- `src/lib/data-loader.ts` — Pass Authorization header to backend API calls
- `src/lib/api-config.ts` — No changes needed
- `next.config.js` — Add rewrite for `/api/me`
- `backend/src/main/java/io/nimtable/Server.java` — Register MeServlet, add Polaris config
- `backend/src/main/java/io/nimtable/Config.java` — Add Polaris management config fields
- `backend/src/main/java/org/apache/iceberg/rest/RESTCatalogServlet.java` — Forward Authorization header to Polaris

### Files to Delete
- `src/contexts/auth-context.tsx`
- `src/lib/auth.ts`
- `src/app/login/page.tsx`
- `src/app/acc-api/` (entire directory)
- `src/lib/acc-api/` (entire directory)
- `src/app/users/` (entire directory)
- `src/components/users/` (entire directory)
- `src/components/shared/permission-guard.tsx`

---

### Task 1: Create Polaris Management Client (Backend)

**Files:**
- Create: `backend/src/main/java/io/nimtable/PolarisManagementClient.java`

- [ ] **Step 1: Create PolarisManagementClient.java**

This HTTP client authenticates to Polaris using nimtable-service credentials and fetches user roles.

```java
package io.nimtable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PolarisManagementClient {
    private static final Logger LOG = LoggerFactory.getLogger(PolarisManagementClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String baseUrl;
    private final String clientId;
    private final String clientSecret;
    private final HttpClient httpClient;

    private String accessToken;
    private Instant tokenExpiry;

    public PolarisManagementClient(String baseUrl, String clientId, String clientSecret) {
        this.baseUrl = baseUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.httpClient = HttpClient.newHttpClient();
    }

    private synchronized String getToken() throws IOException, InterruptedException {
        if (accessToken != null && tokenExpiry != null && Instant.now().isBefore(tokenExpiry)) {
            return accessToken;
        }

        String body =
                "grant_type=client_credentials"
                        + "&client_id="
                        + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                        + "&client_secret="
                        + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8)
                        + "&scope="
                        + URLEncoder.encode("PRINCIPAL_ROLE:ALL", StandardCharsets.UTF_8);

        HttpRequest request =
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/api/catalog/v1/oauth/tokens"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();

        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            throw new IOException(
                    "Failed to obtain Polaris token: " + response.statusCode() + " " + response.body());
        }

        JsonNode json = MAPPER.readTree(response.body());
        accessToken = json.get("access_token").asText();
        int expiresIn = json.has("expires_in") ? json.get("expires_in").asInt() : 3600;
        tokenExpiry = Instant.now().plusSeconds(expiresIn - 60);

        return accessToken;
    }

    public record UserInfo(String email, List<String> roles, List<String> catalogs) {}

    public UserInfo getUserInfo(String principalName) throws IOException, InterruptedException {
        String token = getToken();

        // Fetch principal roles
        HttpRequest request =
                HttpRequest.newBuilder()
                        .uri(
                                URI.create(
                                        baseUrl
                                                + "/api/management/v1/principals/"
                                                + URLEncoder.encode(
                                                        principalName, StandardCharsets.UTF_8)
                                                + "/principal-roles"))
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "application/json")
                        .GET()
                        .build();

        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        List<String> roles = new ArrayList<>();
        if (response.statusCode() == 200) {
            JsonNode json = MAPPER.readTree(response.body());
            JsonNode rolesNode = json.get("roles");
            if (rolesNode != null && rolesNode.isArray()) {
                for (JsonNode role : rolesNode) {
                    JsonNode nameNode =
                            role.has("principalRole")
                                    ? role.get("principalRole").get("name")
                                    : role.get("name");
                    if (nameNode != null) {
                        roles.add(nameNode.asText());
                    }
                }
            }
        } else if (response.statusCode() == 404) {
            LOG.warn("Principal not found in Polaris: {}", principalName);
        } else {
            LOG.error(
                    "Failed to fetch principal roles: {} {}",
                    response.statusCode(),
                    response.body());
        }

        // Fetch catalogs list
        List<String> catalogs = new ArrayList<>();
        HttpRequest catalogsRequest =
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/api/management/v1/catalogs"))
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "application/json")
                        .GET()
                        .build();

        HttpResponse<String> catalogsResponse =
                httpClient.send(catalogsRequest, HttpResponse.BodyHandlers.ofString());

        if (catalogsResponse.statusCode() == 200) {
            JsonNode json = MAPPER.readTree(catalogsResponse.body());
            JsonNode catalogsNode = json.get("catalogs");
            if (catalogsNode != null && catalogsNode.isArray()) {
                for (JsonNode catalog : catalogsNode) {
                    JsonNode nameNode =
                            catalog.has("name")
                                    ? catalog.get("name")
                                    : catalog.get("catalog") != null
                                            ? catalog.get("catalog").get("name")
                                            : null;
                    if (nameNode != null) {
                        catalogs.add(nameNode.asText());
                    }
                }
            }
        }

        return new UserInfo(principalName, roles, catalogs);
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run:
```bash
cd backend && ./gradlew compileJava 2>&1 | tail -5
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add backend/src/main/java/io/nimtable/PolarisManagementClient.java
git commit -m "feat: add PolarisManagementClient for Management API calls"
```

---

### Task 2: Create MeServlet (Backend)

**Files:**
- Create: `backend/src/main/java/io/nimtable/MeServlet.java`
- Modify: `backend/src/main/java/io/nimtable/Server.java:240-255`
- Modify: `backend/src/main/java/io/nimtable/Config.java`

- [ ] **Step 1: Read current Config.java to understand the record structure**

```bash
cat backend/src/main/java/io/nimtable/Config.java
```

- [ ] **Step 2: Add Polaris management fields to Config.java**

Add a new `polaris` record to the Config class. The exact edit depends on the current structure, but add:

```java
public record Polaris(String baseUrl, String clientId, String clientSecret) {}
```

And add `Polaris polaris()` to the main Config record. If Config is a record, add the field. If it's a class, add the getter.

- [ ] **Step 3: Create MeServlet.java**

```java
package io.nimtable;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class MeServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(MeServlet.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final PolarisManagementClient polarisClient;

    public MeServlet(PolarisManagementClient polarisClient) {
        this.polarisClient = polarisClient;
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        response.setContentType("application/json");

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            MAPPER.writeValue(
                    response.getWriter(), Map.of("error", "No Authorization header provided"));
            return;
        }

        String token = authHeader.substring(7);
        String email = extractEmailFromToken(token);

        if (email == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            MAPPER.writeValue(
                    response.getWriter(), Map.of("error", "Could not extract email from token"));
            return;
        }

        try {
            PolarisManagementClient.UserInfo userInfo = polarisClient.getUserInfo(email);
            Map<String, Object> result = new HashMap<>();
            result.put("email", userInfo.email());
            result.put("roles", userInfo.roles());
            result.put("catalogs", userInfo.catalogs());

            response.setStatus(HttpServletResponse.SC_OK);
            MAPPER.writeValue(response.getWriter(), result);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            MAPPER.writeValue(response.getWriter(), Map.of("error", "Request interrupted"));
        } catch (Exception e) {
            LOG.error("Failed to fetch user info from Polaris", e);
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            MAPPER.writeValue(
                    response.getWriter(), Map.of("error", "Failed to fetch user info"));
        }
    }

    private String extractEmailFromToken(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) {
                return null;
            }
            String payload =
                    new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            var json = MAPPER.readTree(payload);
            if (json.has("preferred_username")) {
                return json.get("preferred_username").asText();
            }
            if (json.has("email")) {
                return json.get("email").asText();
            }
            if (json.has("upn")) {
                return json.get("upn").asText();
            }
            return null;
        } catch (Exception e) {
            LOG.warn("Failed to decode JWT payload", e);
            return null;
        }
    }
}
```

- [ ] **Step 4: Register MeServlet and PolarisManagementClient in Server.java**

In `Server.java`, after the existing servlet registrations (around line 255), add:

```java
// Initialize Polaris Management Client (for /api/me endpoint)
String polarisBaseUrl = System.getenv("POLARIS_BASE_URL");
String polarisMgmtClientId = System.getenv("POLARIS_MGMT_CLIENT_ID");
String polarisMgmtClientSecret = System.getenv("POLARIS_MGMT_CLIENT_SECRET");

if (polarisBaseUrl != null && polarisMgmtClientId != null && polarisMgmtClientSecret != null) {
    PolarisManagementClient polarisClient =
            new PolarisManagementClient(polarisBaseUrl, polarisMgmtClientId, polarisMgmtClientSecret);
    apiContext.addServlet(
            new ServletHolder("me", new MeServlet(polarisClient)), "/me");
    LOG.info("Registered /api/me endpoint with Polaris Management API at {}", polarisBaseUrl);
} else {
    LOG.warn("Polaris Management API credentials not configured — /api/me endpoint disabled");
}
```

- [ ] **Step 5: Verify it compiles**

Run:
```bash
cd backend && ./gradlew compileJava 2>&1 | tail -5
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/io/nimtable/MeServlet.java backend/src/main/java/io/nimtable/Server.java backend/src/main/java/io/nimtable/Config.java
git commit -m "feat: add /api/me endpoint for Polaris user role resolution"
```

---

### Task 3: Forward Authorization Header in RESTCatalogServlet

**Files:**
- Modify: `backend/src/main/java/org/apache/iceberg/rest/RESTCatalogServlet.java:91-124`

The current `RESTCatalogServlet` already collects all request headers (line 203-205 in `ServletRequestContext.from()`) and passes them through `context.headers()`. The `RESTCatalogAdapter.buildRequest()` (line 637-662) includes these headers in the request.

However, the adapter currently operates on a **local** Iceberg catalog (Hadoop, JDBC, etc.) — not a remote Polaris REST catalog. The local catalog ignores the Authorization header. For REST-type catalogs that proxy to Polaris, we need to ensure the Authorization header is forwarded.

The key insight: when Nimtable registers a catalog of type `rest` (pointing at Polaris), `CatalogUtil.buildIcebergCatalog()` in Server.java creates a `RESTCatalog` instance that handles its own HTTP calls to Polaris. The `RESTCatalogAdapter` wraps this to handle servlet routing, but the underlying `RESTCatalog` makes its own authenticated calls.

For user token passthrough, we need to modify how `rest`-type catalogs authenticate their calls to Polaris.

- [ ] **Step 1: Modify Server.java registerCatalog to pass user tokens for REST catalogs**

The approach: for REST-type catalogs, instead of using the `RESTCatalogAdapter` (which wraps a local catalog), we need to proxy requests directly to Polaris with the user's token. Add a new `PolarisProxyServlet` that forwards requests to Polaris with the user's Authorization header.

Create `backend/src/main/java/io/nimtable/PolarisProxyServlet.java`:

```java
package io.nimtable;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PolarisProxyServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(PolarisProxyServlet.class);
    private static final Set<String> HOP_BY_HOP =
            Set.of(
                    "connection",
                    "keep-alive",
                    "proxy-authenticate",
                    "proxy-authorization",
                    "te",
                    "trailers",
                    "transfer-encoding",
                    "upgrade",
                    "host",
                    "content-length");

    private final String polarisBaseUrl;
    private final String catalogName;
    private final HttpClient httpClient;

    public PolarisProxyServlet(String polarisBaseUrl, String catalogName) {
        this.polarisBaseUrl = polarisBaseUrl;
        this.catalogName = catalogName;
        this.httpClient =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        // Build the target URL: /api/catalog/<catalogName>/v1/... -> polarisBaseUrl/api/catalog/v1/...
        // The servlet is mounted at /catalog/<catalogName>/* so pathInfo is everything after that
        String pathInfo = req.getPathInfo();
        if (pathInfo == null) {
            pathInfo = "";
        }
        String targetUrl =
                polarisBaseUrl + "/api/catalog/v1" + pathInfo;
        String queryString = req.getQueryString();
        if (queryString != null && !queryString.isEmpty()) {
            targetUrl += "?" + queryString;
        }

        LOG.debug("Proxying {} {} -> {}", req.getMethod(), req.getRequestURI(), targetUrl);

        // Read request body for POST/PUT/PATCH
        byte[] requestBody = null;
        if ("POST".equalsIgnoreCase(req.getMethod())
                || "PUT".equalsIgnoreCase(req.getMethod())
                || "PATCH".equalsIgnoreCase(req.getMethod())) {
            requestBody = req.getInputStream().readAllBytes();
        }

        // Build the proxy request
        HttpRequest.Builder builder =
                HttpRequest.newBuilder()
                        .uri(URI.create(targetUrl))
                        .timeout(Duration.ofSeconds(60));

        // Forward headers (including Authorization)
        var headerNames = req.getHeaderNames();
        while (headerNames.hasMoreElements()) {
            String name = headerNames.nextElement();
            if (!HOP_BY_HOP.contains(name.toLowerCase())) {
                builder.header(name, req.getHeader(name));
            }
        }

        // Set method and body
        switch (req.getMethod().toUpperCase()) {
            case "GET":
                builder.GET();
                break;
            case "DELETE":
                builder.DELETE();
                break;
            case "HEAD":
                builder.method("HEAD", HttpRequest.BodyPublishers.noBody());
                break;
            case "POST":
                builder.POST(
                        requestBody != null
                                ? HttpRequest.BodyPublishers.ofByteArray(requestBody)
                                : HttpRequest.BodyPublishers.noBody());
                break;
            case "PUT":
                builder.PUT(
                        requestBody != null
                                ? HttpRequest.BodyPublishers.ofByteArray(requestBody)
                                : HttpRequest.BodyPublishers.noBody());
                break;
            default:
                builder.method(
                        req.getMethod(),
                        requestBody != null
                                ? HttpRequest.BodyPublishers.ofByteArray(requestBody)
                                : HttpRequest.BodyPublishers.noBody());
        }

        try {
            HttpResponse<byte[]> proxyResponse =
                    httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());

            resp.setStatus(proxyResponse.statusCode());
            proxyResponse
                    .headers()
                    .map()
                    .forEach(
                            (name, values) -> {
                                if (!HOP_BY_HOP.contains(name.toLowerCase())
                                        && !name.startsWith(":")) {
                                    for (String value : values) {
                                        resp.addHeader(name, value);
                                    }
                                }
                            });

            byte[] responseBody = proxyResponse.body();
            if (responseBody != null && responseBody.length > 0) {
                resp.setContentLength(responseBody.length);
                try (OutputStream out = resp.getOutputStream()) {
                    out.write(responseBody);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            resp.setStatus(HttpServletResponse.SC_GATEWAY_TIMEOUT);
        } catch (Exception e) {
            LOG.error("Proxy error for {} {}", req.getMethod(), targetUrl, e);
            resp.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
        }
    }
}
```

- [ ] **Step 2: Modify Server.java registerCatalog to use PolarisProxyServlet for REST catalogs**

In `Server.java`, modify the `registerCatalog` method. After line 163 (inside the try block), add a check for REST-type catalogs:

```java
public static synchronized void registerCatalog(String name, Map<String, String> properties) {
    LOG.info("Dynamically registering catalog: {} with properties: {}", name, properties);
    if (apiContext == null) {
        throw new IllegalStateException("API context is not initialized yet");
    }
    if (CATALOG_ADAPTERS.containsKey(name)) {
        LOG.info("Catalog already registered, replacing: {}", name);
        unregisterCatalog(name);
    }
    try {
        String catalogType = properties.get("type");
        String polarisBaseUrl = System.getenv("POLARIS_BASE_URL");

        // For REST-type catalogs with POLARIS_BASE_URL configured, use proxy servlet
        // to forward user Azure AD tokens directly to Polaris
        if ("rest".equalsIgnoreCase(catalogType) && polarisBaseUrl != null) {
            LOG.info("Registering REST catalog {} as Polaris proxy (token passthrough)", name);

            final boolean wasStarted = apiContext.isStarted();
            if (wasStarted) {
                apiContext.stop();
            }

            removeCatalogServletMappings(name);

            PolarisProxyServlet proxyServlet = new PolarisProxyServlet(polarisBaseUrl, name);
            ServletHolder servletHolder =
                    new ServletHolder("iceberg-rest-" + name, proxyServlet);
            apiContext.getServletHandler().addServlet(servletHolder);
            ServletMapping mapping = new ServletMapping();
            mapping.setServletName(servletHolder.getName());
            mapping.setPathSpec("/catalog/" + name + "/*");
            apiContext.getServletHandler().addServletMapping(mapping);

            if (wasStarted) {
                apiContext.start();
            }

            LOG.info("Successfully registered Polaris proxy catalog: {}", name);
            return;
        }

        // For non-REST catalogs, use the existing RESTCatalogAdapter approach
        org.apache.iceberg.catalog.Catalog icebergCatalog =
                CatalogUtil.buildIcebergCatalog(name, properties, new Configuration());

        RESTCatalogAdapter adapter = new RESTCatalogAdapter(icebergCatalog);
        // ... rest of existing code ...
```

The key change: REST catalogs pointing at Polaris now use `PolarisProxyServlet` which forwards the user's `Authorization: Bearer <azure-ad-token>` header directly to Polaris. Non-REST catalogs (hadoop, jdbc, etc.) continue to use the existing `RESTCatalogAdapter`.

- [ ] **Step 3: Verify it compiles**

Run:
```bash
cd backend && ./gradlew compileJava 2>&1 | tail -5
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/io/nimtable/PolarisProxyServlet.java backend/src/main/java/io/nimtable/Server.java
git commit -m "feat: proxy REST catalog requests to Polaris with user token passthrough"
```

---

### Task 4: Rewrite Next.js Middleware for OAuth2 Proxy

**Files:**
- Modify: `src/middleware.ts`

The current middleware verifies JWT tokens from the internal auth system. Replace it to:
1. Forward Azure AD tokens from OAuth2 proxy to the Java backend
2. Remove JWT verification and login redirects (OAuth2 proxy handles this)

- [ ] **Step 1: Rewrite src/middleware.ts**

Replace the entire contents of `src/middleware.ts`:

```typescript
import { NextResponse } from "next/server"
import type { NextRequest } from "next/server"
import { getJavaApiBaseUrl } from "./lib/api-config"

export function middleware(request: NextRequest) {
  const { pathname } = request.nextUrl

  // Skip middleware for static assets
  if (
    pathname.startsWith("/_next/static") ||
    pathname.startsWith("/_next/image") ||
    pathname === "/favicon.ico" ||
    /\.(svg|png|jpg|jpeg|gif|webp|ico|bmp|avif)$/i.test(pathname)
  ) {
    return NextResponse.next()
  }

  // Proxy /api/* requests to the Java backend
  if (
    pathname.startsWith("/api/") &&
    !pathname.startsWith("/api/agent/") &&
    !pathname.startsWith("/api/ai-settings") &&
    !pathname.startsWith("/api/me")
  ) {
    const javaApiBaseUrl = getJavaApiBaseUrl()
    if (!javaApiBaseUrl) {
      return NextResponse.json(
        { error: "JAVA_API_URL is not set" },
        { status: 500 }
      )
    }

    const destination = `${javaApiBaseUrl}${pathname}${request.nextUrl.search}`
    const response = NextResponse.rewrite(new URL(destination))

    // Forward the Azure AD token from OAuth2 proxy to the Java backend
    const accessToken = request.headers.get("x-forwarded-access-token")
    if (accessToken) {
      response.headers.set("Authorization", `Bearer ${accessToken}`)
    }

    return response
  }

  // Proxy /api/me to the Java backend
  if (pathname === "/api/me") {
    const javaApiBaseUrl = getJavaApiBaseUrl()
    if (!javaApiBaseUrl) {
      return NextResponse.json(
        { error: "JAVA_API_URL is not set" },
        { status: 500 }
      )
    }

    const destination = `${javaApiBaseUrl}/api/me`
    const response = NextResponse.rewrite(new URL(destination))

    const accessToken = request.headers.get("x-forwarded-access-token")
    if (accessToken) {
      response.headers.set("Authorization", `Bearer ${accessToken}`)
    }

    return response
  }

  // All other paths: just pass through (OAuth2 proxy handles auth)
  return NextResponse.next()
}

export const config = {
  matcher: [
    "/api/:path*",
    "/((?!_next/static|_next/image|favicon\\.ico).*)",
  ],
}
```

- [ ] **Step 2: Commit**

```bash
git add src/middleware.ts
git commit -m "feat: rewrite middleware for OAuth2 proxy token forwarding"
```

---

### Task 5: Create User Context (Frontend)

**Files:**
- Create: `src/contexts/user-context.tsx`
- Modify: `src/app/layout.tsx`

- [ ] **Step 1: Create src/contexts/user-context.tsx**

```typescript
"use client"

import * as React from "react"
import { useQuery } from "@tanstack/react-query"

interface PolarisUser {
  email: string
  roles: string[]
  catalogs: string[]
}

interface UserContextType {
  user: PolarisUser | null
  isLoading: boolean
  isAdmin: boolean
  logout: () => void
}

const UserContext = React.createContext<UserContextType | undefined>(undefined)

export function UserProvider({ children }: { children: React.ReactNode }) {
  const { data: user, isLoading } = useQuery<PolarisUser | null>({
    queryKey: ["currentUser"],
    queryFn: async () => {
      const res = await fetch("/api/me")
      if (!res.ok) {
        if (res.status === 401) {
          return null
        }
        throw new Error("Failed to fetch user info")
      }
      return res.json()
    },
    retry: false,
    staleTime: 5 * 60 * 1000, // 5 minutes
  })

  const isAdmin = React.useMemo(
    () => user?.roles?.includes("iceberg-admin") ?? false,
    [user]
  )

  const logout = React.useCallback(() => {
    window.location.href = "/oauth2/sign_out?rd=/"
  }, [])

  return (
    <UserContext.Provider
      value={{
        user: user ?? null,
        isLoading,
        isAdmin,
        logout,
      }}
    >
      {children}
    </UserContext.Provider>
  )
}

export function useUser() {
  const context = React.useContext(UserContext)
  if (context === undefined) {
    throw new Error("useUser must be used within a UserProvider")
  }
  return context
}
```

- [ ] **Step 2: Update src/app/layout.tsx to use UserProvider**

Replace the `AuthProvider` import and usage:

Change line 24 from:
```typescript
import { AuthProvider } from "@/contexts/auth-context"
```
to:
```typescript
import { UserProvider } from "@/contexts/user-context"
```

Change line 59 from:
```typescript
<AuthProvider>
```
to:
```typescript
<UserProvider>
```

Change line 71 from:
```typescript
</AuthProvider>
```
to:
```typescript
</UserProvider>
```

- [ ] **Step 3: Commit**

```bash
git add src/contexts/user-context.tsx src/app/layout.tsx
git commit -m "feat: add UserProvider with Polaris user context, replace AuthProvider"
```

---

### Task 6: Update Dashboard Layout

**Files:**
- Modify: `src/components/layouts/dashboard-layout.tsx`

- [ ] **Step 1: Update dashboard-layout.tsx to use new user context**

Replace the contents of `dashboard-layout.tsx`:

```typescript
"use client"

import type React from "react"

import { Sidebar } from "../sidebar"
import {
  Bot,
  ChevronDown,
  Database,
  LogOut,
  Settings,
  UserIcon,
} from "lucide-react"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { useUser } from "@/contexts/user-context"
import Link from "next/link"
import { useSearchParams } from "next/navigation"

export function DashboardLayout({
  title,
  children,
}: {
  title: string
  children: React.ReactNode
}) {
  const { user, logout } = useUser()
  const searchParams = useSearchParams()
  const catalogParam = searchParams.get("catalog")

  const displayName = user?.email?.split("@")[0]?.replace(".", " ") ?? ""

  return (
    <div className="relative flex h-screen max-h-screen overflow-hidden w-full bg-gray-50">
      <div className="pointer-events-none absolute left-0 right-0 top-14 border-b border-border" />
      <Sidebar />
      <div className="flex-1 h-full overflow-hidden">
        <header className="bg-card">
          <div className="flex items-center justify-between px-6 h-14 bg-card">
            <h1 className="text-sm font-normal text-card-foreground">
              {title}
            </h1>
            <div className="flex items-center gap-4">
              {catalogParam && (
                <Link
                  href={`/data/catalog?catalog=${encodeURIComponent(catalogParam)}`}
                  className="flex items-center gap-2 rounded-md p-2 text-sm text-muted-foreground hover:bg-gray-100 hover:text-foreground"
                  title="Open catalog details"
                >
                  <Database className="w-4 h-4" />
                  <span className="max-w-[220px] truncate">{catalogParam}</span>
                </Link>
              )}

              <DropdownMenu>
                <DropdownMenuTrigger className="flex cursor-pointer items-center gap-2 rounded-md p-2 hover:bg-gray-100">
                  <div className="flex items-center gap-2 text-sm text-muted-foreground hover:text-foreground">
                    <UserIcon className="w-4 h-4" />
                    <span>{displayName}</span>
                    <ChevronDown className="w-4 h-4" />
                  </div>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end">
                  <DropdownMenuItem className="cursor-pointer" asChild>
                    <Link href="/settings/account">
                      <Settings className="mr-2 h-4 w-4" />
                      <span>Account Settings</span>
                    </Link>
                  </DropdownMenuItem>
                  <DropdownMenuItem className="cursor-pointer" asChild>
                    <Link href="/settings/ai">
                      <Bot className="mr-2 h-4 w-4" />
                      <span>AI Settings</span>
                    </Link>
                  </DropdownMenuItem>
                  <DropdownMenuSeparator />
                  <DropdownMenuItem className="cursor-pointer" onClick={logout}>
                    <LogOut className="mr-2 h-4 w-4" />
                    <span>Sign Out</span>
                  </DropdownMenuItem>
                </DropdownMenuContent>
              </DropdownMenu>
            </div>
          </div>
        </header>
        <main className="flex-1 overflow-auto h-[calc(100vh-56px)]">
          {children}
        </main>
      </div>
    </div>
  )
}
```

Key changes:
- Import `useUser` instead of `useAuth`
- Display name derived from email (e.g., "christopher loumeau" from "christopher.loumeau@exosfinancial.com")
- Removed "Users" menu item (no longer needed)
- Logout redirects to OAuth2 proxy sign-out

- [ ] **Step 2: Commit**

```bash
git add src/components/layouts/dashboard-layout.tsx
git commit -m "feat: update dashboard layout to use Polaris user context"
```

---

### Task 7: Rewrite Account Settings Page

**Files:**
- Modify: `src/app/settings/account/page.tsx`

- [ ] **Step 1: Rewrite src/app/settings/account/page.tsx**

Replace the entire contents with a read-only profile + roles view:

```typescript
"use client"

import { useUser } from "@/contexts/user-context"
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import { Badge } from "@/components/ui/badge"
import { Skeleton } from "@/components/ui/skeleton"
import { Shield, Mail, Database, Info } from "lucide-react"

export default function AccountSettingsPage() {
  const { user, isLoading } = useUser()

  if (isLoading) {
    return (
      <div className="p-6 space-y-6 max-w-2xl">
        <Skeleton className="h-8 w-48" />
        <Skeleton className="h-32 w-full" />
        <Skeleton className="h-32 w-full" />
      </div>
    )
  }

  return (
    <div className="p-6 space-y-6 max-w-2xl">
      <h2 className="text-lg font-semibold">Account</h2>

      {/* Profile Card */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base">Profile</CardTitle>
          <CardDescription>
            Your identity is managed through your organization&apos;s Azure AD
            account.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          <div className="flex items-center gap-3">
            <Mail className="h-4 w-4 text-muted-foreground" />
            <span className="text-sm">{user?.email ?? "Unknown"}</span>
          </div>
        </CardContent>
      </Card>

      {/* Roles Card */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base flex items-center gap-2">
            <Shield className="h-4 w-4" />
            Roles
          </CardTitle>
          <CardDescription>
            Your data access permissions are managed by your catalog
            administrator.
          </CardDescription>
        </CardHeader>
        <CardContent>
          {user?.roles && user.roles.length > 0 ? (
            <div className="flex flex-wrap gap-2">
              {user.roles.map((role) => (
                <Badge key={role} variant="secondary">
                  {role}
                </Badge>
              ))}
            </div>
          ) : (
            <p className="text-sm text-muted-foreground">
              No roles assigned. Contact your administrator to request access.
            </p>
          )}
        </CardContent>
      </Card>

      {/* Catalogs Card */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base flex items-center gap-2">
            <Database className="h-4 w-4" />
            Catalogs
          </CardTitle>
          <CardDescription>
            Catalogs available in your Polaris instance.
          </CardDescription>
        </CardHeader>
        <CardContent>
          {user?.catalogs && user.catalogs.length > 0 ? (
            <div className="flex flex-wrap gap-2">
              {user.catalogs.map((catalog) => (
                <Badge key={catalog} variant="outline">
                  {catalog}
                </Badge>
              ))}
            </div>
          ) : (
            <p className="text-sm text-muted-foreground">
              No catalogs available.
            </p>
          )}
        </CardContent>
      </Card>

      {/* Access Info */}
      <div className="flex items-start gap-2 rounded-lg border p-4 text-sm text-muted-foreground">
        <Info className="h-4 w-4 mt-0.5 shrink-0" />
        <p>
          Not seeing what you expect? Contact your catalog administrator to
          request access to additional namespaces or catalogs.
        </p>
      </div>
    </div>
  )
}
```

- [ ] **Step 2: Commit**

```bash
git add src/app/settings/account/page.tsx
git commit -m "feat: rewrite account settings to show Polaris roles (read-only)"
```

---

### Task 8: Add Empty State Messaging to Data Pages

**Files:**
- Modify: `src/app/data/namespaces/NamespacesContent.tsx`
- Modify: `src/app/data/catalogs/CatalogsContent.tsx`
- Modify: `src/app/data/tables/TablesContent.tsx`

- [ ] **Step 1: Read current empty state handling in each file**

```bash
grep -n "empty\|no.*found\|no.*available\|No " src/app/data/namespaces/NamespacesContent.tsx src/app/data/catalogs/CatalogsContent.tsx src/app/data/tables/TablesContent.tsx
```

- [ ] **Step 2: Add access guidance to empty states in NamespacesContent.tsx**

Find the existing empty state (where it shows "no namespaces found" or similar) and add after it:

```tsx
<p className="text-sm text-muted-foreground mt-2">
  Not seeing what you expect? Contact your admin to request access.
</p>
```

- [ ] **Step 3: Add access guidance to empty states in CatalogsContent.tsx**

Same pattern — find the empty state and add the guidance text.

- [ ] **Step 4: Add access guidance to empty states in TablesContent.tsx**

Same pattern — find the empty state and add the guidance text.

- [ ] **Step 5: Commit**

```bash
git add src/app/data/namespaces/NamespacesContent.tsx src/app/data/catalogs/CatalogsContent.tsx src/app/data/tables/TablesContent.tsx
git commit -m "feat: add access guidance to empty state messaging"
```

---

### Task 9: Gate Catalog Management on Admin Role

**Files:**
- Modify: `src/app/data/catalogs/CatalogsContent.tsx`

- [ ] **Step 1: Read CatalogsContent.tsx to find catalog add/delete buttons**

```bash
grep -n "add\|delete\|create\|remove\|Add\|Delete\|Create\|Remove" src/app/data/catalogs/CatalogsContent.tsx | head -20
```

- [ ] **Step 2: Import useUser and conditionally render admin buttons**

At the top of CatalogsContent.tsx, add:
```typescript
import { useUser } from "@/contexts/user-context"
```

Inside the component, add:
```typescript
const { isAdmin } = useUser()
```

Wrap any "Add Catalog", "Delete Catalog", or similar buttons with:
```tsx
{isAdmin && (
  <Button ...>Add Catalog</Button>
)}
```

- [ ] **Step 3: Commit**

```bash
git add src/app/data/catalogs/CatalogsContent.tsx
git commit -m "feat: gate catalog management buttons on admin role"
```

---

### Task 10: Delete Old Auth System Files

**Files:**
- Delete: `src/contexts/auth-context.tsx`
- Delete: `src/lib/auth.ts`
- Delete: `src/app/login/page.tsx` (and layout if exists)
- Delete: `src/app/acc-api/` (entire directory)
- Delete: `src/lib/acc-api/` (entire directory)
- Delete: `src/app/users/` (entire directory)
- Delete: `src/components/users/` (entire directory)
- Delete: `src/components/shared/permission-guard.tsx`

- [ ] **Step 1: Delete all old auth files**

```bash
rm -f src/contexts/auth-context.tsx
rm -f src/lib/auth.ts
rm -rf src/app/login
rm -rf src/app/acc-api
rm -rf src/lib/acc-api
rm -rf src/app/users
rm -rf src/components/users
rm -f src/components/shared/permission-guard.tsx
```

- [ ] **Step 2: Search for any remaining imports of deleted files**

```bash
grep -rn "auth-context\|acc-api\|permission-guard\|/login\|useAuth\|PermissionGuard\|usePermission\|useRoleHierarchy" src/ --include="*.tsx" --include="*.ts" | grep -v node_modules | grep -v ".next"
```

Fix any remaining references found. Common ones:
- If any file still imports from `auth-context`, switch to `user-context`
- If any file still imports from `acc-api`, remove the import and related code
- If any file uses `PermissionGuard`, replace with `isAdmin` check from `useUser()`

- [ ] **Step 3: Verify the project builds**

```bash
cd /Users/chrisloumeau/dev/nimtable-exos && pnpm build 2>&1 | tail -20
```

Fix any build errors.

- [ ] **Step 4: Commit**

```bash
git add -A
git commit -m "chore: remove old internal auth system (JWT, login, users, acc-api)"
```

---

### Task 11: Update next.config.js

**Files:**
- Modify: `next.config.js`

- [ ] **Step 1: Remove the redirect from / to /dashboard if login page is gone**

The current redirect from `/` to `/dashboard` is fine to keep. But remove the login page from any explicit routing.

Also, update the dev rewrites to include `/api/me`:

```javascript
/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "standalone",
  rewrites: () => [
    {
      source: "/api/me",
      destination: "http://localhost:8182/api/me",
    },
    {
      source: "/api/:path*",
      destination: "http://localhost:8182/api/:path*",
    },
  ],
  async redirects() {
    return [
      {
        source: "/",
        destination: "/dashboard",
        permanent: false,
      },
    ]
  },
  eslint: {
    ignoreDuringBuilds: true,
  },
}

module.exports = nextConfig
```

- [ ] **Step 2: Commit**

```bash
git add next.config.js
git commit -m "feat: add /api/me rewrite to next.config.js"
```

---

### Task 12: Verify Full Build and Integration

**Files:** None (verification only)

- [ ] **Step 1: Verify frontend builds**

```bash
cd /Users/chrisloumeau/dev/nimtable-exos && pnpm build 2>&1 | tail -20
```
Expected: Build succeeds with no errors

- [ ] **Step 2: Verify backend compiles**

```bash
cd /Users/chrisloumeau/dev/nimtable-exos/backend && ./gradlew compileJava 2>&1 | tail -5
```
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Check for any TypeScript errors**

```bash
cd /Users/chrisloumeau/dev/nimtable-exos && npx tsc --noEmit 2>&1 | tail -20
```

Fix any remaining type errors.

- [ ] **Step 4: Final commit if any fixes were needed**

```bash
git add -A
git commit -m "fix: resolve build errors from auth migration"
```
