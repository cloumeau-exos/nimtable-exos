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
            MAPPER.writeValue(response.getWriter(), Map.of("error", "Failed to fetch user info"));
        }
    }

    private String extractEmailFromToken(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) return null;
            String payload =
                    new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            var json = MAPPER.readTree(payload);
            if (json.has("preferred_username")) return json.get("preferred_username").asText();
            if (json.has("email")) return json.get("email").asText();
            if (json.has("upn")) return json.get("upn").asText();
            return null;
        } catch (Exception e) {
            LOG.warn("Failed to decode JWT payload", e);
            return null;
        }
    }
}
