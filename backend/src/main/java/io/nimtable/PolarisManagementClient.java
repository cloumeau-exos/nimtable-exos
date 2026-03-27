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
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** HTTP client for the Polaris Management API. */
public class PolarisManagementClient {

    private static final Logger LOG = LoggerFactory.getLogger(PolarisManagementClient.class);

    /** Holds resolved user identity from Polaris. */
    public record UserInfo(String email, List<String> roles, List<String> catalogs) {}

    private final String baseUrl;
    private final String clientId;
    private final String clientSecret;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    // Token cache fields
    private volatile String cachedToken;
    private volatile Instant tokenExpiresAt;

    public PolarisManagementClient(String baseUrl, String clientId, String clientSecret) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Returns a valid access token, refreshing via client_credentials if the cached one has
     * expired.
     */
    private synchronized String getAccessToken() throws IOException, InterruptedException {
        if (cachedToken != null && tokenExpiresAt != null && Instant.now().isBefore(tokenExpiresAt)) {
            return cachedToken;
        }

        String body =
                "grant_type="
                        + encode("client_credentials")
                        + "&client_id="
                        + encode(clientId)
                        + "&client_secret="
                        + encode(clientSecret)
                        + "&scope="
                        + encode("PRINCIPAL_ROLE:ALL");

        HttpRequest request =
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/api/catalog/v1/oauth/tokens"))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();

        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            throw new IOException(
                    "Failed to obtain access token from Polaris. Status: "
                            + response.statusCode()
                            + " Body: "
                            + response.body());
        }

        JsonNode json = objectMapper.readTree(response.body());
        String token = json.path("access_token").asText(null);
        if (token == null || token.isEmpty()) {
            throw new IOException(
                    "Polaris token response did not contain 'access_token': " + response.body());
        }

        // expires_in is in seconds; cache the token but expire it 60s early
        int expiresIn = json.path("expires_in").asInt(3600);
        int effectiveTtl = Math.max(0, expiresIn - 60);

        cachedToken = token;
        tokenExpiresAt = Instant.now().plusSeconds(effectiveTtl);
        LOG.debug("Obtained new Polaris access token, effective TTL={}s", effectiveTtl);

        return cachedToken;
    }

    /**
     * Fetches a UserInfo for the given Polaris principal name.
     *
     * <p>Returns empty roles when the principal is not found (404).
     */
    public UserInfo getUserInfo(String principalName) throws IOException, InterruptedException {
        String token = getAccessToken();

        // Fetch principal roles
        List<String> roles = fetchPrincipalRoles(principalName, token);

        // Fetch available catalogs
        List<String> catalogs = fetchCatalogs(token);

        // Use principalName as email since Polaris may not expose an email field
        return new UserInfo(principalName, roles, catalogs);
    }

    private List<String> fetchPrincipalRoles(String principalName, String token)
            throws IOException, InterruptedException {
        String encodedName = encode(principalName);
        HttpRequest request =
                HttpRequest.newBuilder()
                        .uri(
                                URI.create(
                                        baseUrl
                                                + "/api/management/v1/principals/"
                                                + encodedName
                                                + "/principal-roles"))
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();

        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() == 404) {
            LOG.warn("Principal '{}' not found in Polaris, returning empty roles.", principalName);
            return List.of();
        }

        if (response.statusCode() == 401) {
            this.cachedToken = null;
            throw new IOException(
                    "Unauthorized fetching principal roles for '"
                            + principalName
                            + "'. Token invalidated. Status: 401 Body: "
                            + response.body());
        }

        if (response.statusCode() != 200) {
            throw new IOException(
                    "Failed to fetch principal roles for '"
                            + principalName
                            + "'. Status: "
                            + response.statusCode()
                            + " Body: "
                            + response.body());
        }

        // Response: {"roles": [{"principalRole": {"name": "role-name"}}]}
        JsonNode json = objectMapper.readTree(response.body());
        JsonNode rolesNode = json.path("roles");

        List<String> roles = new ArrayList<>();
        if (rolesNode.isArray()) {
            for (JsonNode roleEntry : rolesNode) {
                String name = roleEntry.path("principalRole").path("name").asText(null);
                if (name != null && !name.isEmpty()) {
                    roles.add(name);
                }
            }
        }
        return roles;
    }

    private List<String> fetchCatalogs(String token) throws IOException, InterruptedException {
        HttpRequest request =
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/api/management/v1/catalogs"))
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();

        HttpResponse<String> response =
                httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() == 401) {
            this.cachedToken = null;
            throw new IOException(
                    "Unauthorized fetching catalogs from Polaris. Token invalidated. Status: 401 Body: "
                            + response.body());
        }

        if (response.statusCode() != 200) {
            throw new IOException(
                    "Failed to fetch catalogs from Polaris. Status: "
                            + response.statusCode()
                            + " Body: "
                            + response.body());
        }

        // Response: {"catalogs": [{"name": "catalog-name"}]}
        JsonNode json = objectMapper.readTree(response.body());
        JsonNode catalogsNode = json.path("catalogs");

        List<String> catalogs = new ArrayList<>();
        if (catalogsNode.isArray()) {
            for (JsonNode catalogEntry : catalogsNode) {
                String name = catalogEntry.path("name").asText(null);
                if (name != null && !name.isEmpty()) {
                    catalogs.add(name);
                }
            }
        }
        return catalogs;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
