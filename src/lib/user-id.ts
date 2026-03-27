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

import { NextRequest } from "next/server"

/**
 * Derives a stable positive numeric user ID from an email address using
 * a simple djb2-style hash. This is used to key per-user records (e.g.
 * AI settings) in tables that predate the OAuth2-proxy auth migration.
 *
 * The result fits in a 32-bit positive integer so it is safe to store in
 * a bigint column.
 */
export function emailToUserId(email: string): number {
  let hash = 5381
  for (let i = 0; i < email.length; i++) {
    hash = (hash * 33) ^ email.charCodeAt(i)
    hash = hash >>> 0 // keep unsigned 32-bit
  }
  // Ensure the value is positive and non-zero
  return (hash % 2_000_000_000) + 1
}

/**
 * Reads the authenticated user's email from the OAuth2-proxy header
 * injected by the reverse proxy, and returns a stable numeric user ID.
 *
 * Returns null when the header is absent (unauthenticated request that
 * somehow bypassed the proxy – treat as 401).
 */
export function getUserId(request: NextRequest | Request): number | null {
  const email =
    request.headers.get("x-auth-request-email") ||
    request.headers.get("x-forwarded-email")
  if (!email) return null
  return emailToUserId(email)
}
