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

    // Strip OAuth2 proxy bloat and only forward essential headers to the backend.
    // Forwarding all headers (cookies, OAuth2 tokens) exceeds Jetty's header size limit.
    const accessToken = request.headers.get("x-forwarded-access-token")
    const requestHeaders = new Headers()
    if (accessToken) {
      requestHeaders.set("Authorization", `Bearer ${accessToken}`)
    }
    const contentType = request.headers.get("content-type")
    if (contentType) requestHeaders.set("Content-Type", contentType)
    const accept = request.headers.get("accept")
    if (accept) requestHeaders.set("Accept", accept)

    return NextResponse.rewrite(new URL(destination), {
      request: { headers: requestHeaders },
    })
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

    const accessToken = request.headers.get("x-forwarded-access-token")
    const requestHeaders = new Headers()
    if (accessToken) {
      requestHeaders.set("Authorization", `Bearer ${accessToken}`)
    }

    return NextResponse.rewrite(new URL(destination), {
      request: { headers: requestHeaders },
    })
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
