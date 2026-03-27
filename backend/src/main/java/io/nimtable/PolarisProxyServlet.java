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

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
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
        this.polarisBaseUrl =
                polarisBaseUrl.endsWith("/")
                        ? polarisBaseUrl.substring(0, polarisBaseUrl.length() - 1)
                        : polarisBaseUrl;
        this.catalogName = catalogName;
        this.httpClient =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String pathInfo = req.getPathInfo();
        if (pathInfo == null) pathInfo = "";

        String targetUrl = polarisBaseUrl + "/api/catalog" + pathInfo;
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
                HttpRequest.newBuilder()
                        .uri(URI.create(targetUrl))
                        .timeout(Duration.ofSeconds(60));

        // Forward headers including Authorization
        var headerNames = req.getHeaderNames();
        while (headerNames.hasMoreElements()) {
            String name = headerNames.nextElement();
            if (!HOP_BY_HOP.contains(name.toLowerCase())) {
                builder.header(name, req.getHeader(name));
            }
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
