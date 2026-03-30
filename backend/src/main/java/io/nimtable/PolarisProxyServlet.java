/*
 * Copyright 2026 Nimtable
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.nimtable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PolarisProxyServlet extends HttpServlet {
    private static final Logger LOG = LoggerFactory.getLogger(PolarisProxyServlet.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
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

    // OAuth2 service credentials — used to obtain a Polaris token for proxied requests.
    // Null when no credential is configured (falls back to forwarding the incoming token).
    private final String oauth2Uri;
    private final String clientId;
    private final String clientSecret;
    private final String scope;

    private volatile String cachedToken;
    private volatile long tokenExpiresAt;

    public PolarisProxyServlet(
            String polarisBaseUrl,
            String catalogName,
            String credential,
            String oauth2Uri,
            String scope) {
        this.polarisBaseUrl =
                polarisBaseUrl.endsWith("/")
                        ? polarisBaseUrl.substring(0, polarisBaseUrl.length() - 1)
                        : polarisBaseUrl;
        this.catalogName = catalogName;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        if (credential != null && credential.contains(":")) {
            String[] parts = credential.split(":", 2);
            this.clientId = parts[0];
            this.clientSecret = parts[1];
        } else {
            this.clientId = null;
            this.clientSecret = null;
        }
        this.oauth2Uri = oauth2Uri;
        this.scope = scope;
    }

    /** Obtain (or return cached) a Polaris service token using client credentials. */
    private synchronized String fetchServiceToken() throws IOException, InterruptedException {
        if (cachedToken != null && System.currentTimeMillis() < tokenExpiresAt - 60_000) {
            return cachedToken;
        }

        String body =
                "grant_type=client_credentials"
                        + "&client_id="
                        + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                        + "&client_secret="
                        + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8)
                        + (scope != null
                                ? "&scope=" + URLEncoder.encode(scope, StandardCharsets.UTF_8)
                                : "");

        HttpRequest tokenRequest =
                HttpRequest.newBuilder()
                        .uri(URI.create(oauth2Uri))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();

        HttpResponse<String> response =
                httpClient.send(tokenRequest, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(
                    "Failed to obtain Polaris token. Status: "
                            + response.statusCode()
                            + " Body: "
                            + response.body());
        }

        JsonNode json = MAPPER.readTree(response.body());
        cachedToken = json.get("access_token").asText();
        long expiresIn = json.path("expires_in").asLong(3600);
        tokenExpiresAt = System.currentTimeMillis() + expiresIn * 1000;
        LOG.debug(
                "Obtained new Polaris service token for catalog {}, expires in {}s",
                catalogName,
                expiresIn);
        return cachedToken;
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String pathInfo = req.getPathInfo();
        if (pathInfo == null) pathInfo = "";

        // Polaris REST catalog paths require the catalog name as a prefix after /v1/:
        //   incoming:  /v1/namespaces           (pathInfo from servlet mapping /catalog/{name}/*)
        //   outgoing:  /api/catalog/v1/{name}/namespaces
        String targetPath;
        if (pathInfo.startsWith("/v1/")) {
            targetPath =
                    "/api/catalog/v1/" + catalogName + "/" + pathInfo.substring("/v1/".length());
        } else {
            // Fallback: forward as-is (e.g. unexpected path shapes)
            targetPath = "/api/catalog" + pathInfo;
        }

        String targetUrl = polarisBaseUrl + targetPath;
        String queryString = req.getQueryString();
        if (queryString != null && !queryString.isEmpty()) {
            targetUrl += "?" + queryString;
        }

        LOG.debug("Proxying {} {} -> {}", req.getMethod(), req.getRequestURI(), targetUrl);

        byte[] requestBody = null;
        String method = req.getMethod().toUpperCase();
        if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
            requestBody = req.getInputStream().readAllBytes();
        }

        HttpRequest.Builder builder =
                HttpRequest.newBuilder().uri(URI.create(targetUrl)).timeout(Duration.ofSeconds(60));

        // Use service credentials to obtain a Polaris token when available;
        // otherwise fall back to forwarding the incoming Authorization header.
        try {
            if (clientId != null && oauth2Uri != null) {
                builder.header("Authorization", "Bearer " + fetchServiceToken());
            } else {
                String auth = req.getHeader("Authorization");
                if (auth != null) {
                    builder.header("Authorization", auth);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            resp.setStatus(HttpServletResponse.SC_GATEWAY_TIMEOUT);
            return;
        } catch (Exception e) {
            LOG.error("Failed to obtain Polaris service token for catalog {}", catalogName, e);
            resp.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
            return;
        }

        String contentType = req.getHeader("Content-Type");
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        String accept = req.getHeader("Accept");
        if (accept != null) {
            builder.header("Accept", accept);
        }

        // Set method and body
        switch (method) {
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
            LOG.debug(
                    "Polaris response {} for {} {}", proxyResponse.statusCode(), method, targetUrl);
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
