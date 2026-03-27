# Polaris User Passthrough — Nimtable Permissions Integration

**Date:** 2026-03-27
**Status:** Approved
**Approach:** Pure Token Forwarding (Approach 1)

## Summary

Replace Nimtable's internal user/auth system with Polaris-driven authorization. Users authenticate via Azure AD (OAuth2 Proxy), their token is forwarded through to Polaris, and Polaris enforces namespace/table-level access. The Nimtable UI reflects what each user can see, shows their Polaris roles in a profile page, and provides guidance when access is restricted.

## Design Decisions

| Decision | Choice | Rationale |
|----------|--------|-----------|
| Auth model | User token passthrough (A) | Polaris is the single enforcer — simplest, most correct |
| Permissions display | Hybrid (C) | Show roles in profile + pre-filter UI based on Polaris responses |
| Internal user system | Replace entirely (A) | Eliminates redundant auth layer; Azure AD + Polaris covers all needs |
| Profile detail level | Summary view (A) | Show roles and accessible catalogs, not full grant breakdown |
| Inaccessible items | Silent omission + access request (C) | Clean UI with guidance for missing access |
| Token forwarding | Frontend passthrough (A) | Forward Azure AD token directly; let Polaris do all the work |

## Architecture

### Authentication Flow

**Current:**
```
Browser → OAuth2 Proxy (Azure AD) → Next.js → Java Backend (nimtable-service creds) → Polaris
```

**New:**
```
Browser → OAuth2 Proxy (Azure AD) → Next.js (reads X-Forwarded-Access-Token) → Java Backend (forwards user token) → Polaris
```

- OAuth2 proxy already sets `X-Forwarded-Access-Token` via `--set-xauthrequest=true`
- Next.js server-side reads this header and forwards it to the Java backend as `Authorization: Bearer <token>`
- The Java backend uses this per-request token when calling Polaris instead of static nimtable-service credentials
- If no token is present or Polaris returns 401, the request fails with an appropriate error

### What Gets Removed

- Login page (`/login`)
- JWT generation/validation (`src/lib/auth.ts`)
- Internal session management
- Prisma User/UserProfile/Role tables and migrations
- ACC API auth endpoints (`/acc-api/auth/*`)
- `/users` page and `UserManagement`, `UserTable` components
- `PermissionGuard` component
- Password change forms in settings
- ACC API client (`acc-api/`)

### What Gets Added/Changed

- `auth-context.tsx` rewritten as `user-context.tsx` — derives identity from OAuth2 proxy headers
- New `useUser()` hook calling `/api/me`
- Logout redirects to `/oauth2/sign_out`

## Backend Changes

### Per-Request Token Forwarding

The `RESTCatalogAdapter` currently creates a static connection to Polaris with nimtable-service credentials at startup. This becomes per-request:

- **Request-scoped token extraction**: `RESTCatalogServlet` reads `Authorization: Bearer <token>` from each incoming request
- **Per-request catalog session**: Instead of a single shared `RESTCatalog` instance per catalog, the adapter creates or caches catalog sessions keyed by token. The Polaris REST catalog client supports passing a bearer token per-request.
- **Token caching**: Cache catalog sessions by token hash with short TTL (~5 minutes). Azure AD tokens last ~1hr, so multiple requests from the same user reuse the same session. Expired sessions are evicted.
- **Non-Polaris catalogs**: If a catalog is type `hadoop`, `jdbc`, etc. (not connected to Polaris), it continues to work as before with no token required. Token forwarding only applies to `rest`-type catalogs pointing at Polaris.

### New `/api/me` Endpoint

A new servlet using `nimtable-service` credentials (not the user's token) to call the Polaris Management API:

- Extracts user's email from the forwarded token (decode JWT `preferred_username` claim)
- Calls `GET /api/management/v1/principals/{email}/principal-roles` to get the user's roles
- Returns:
  ```json
  {
    "email": "christopher.loumeau@exosfinancial.com",
    "displayName": "Christopher Loumeau",
    "roles": ["iceberg-admin", "personal-christopher-loumeau-owner"],
    "catalogs": ["iceberg-dev"]
  }
  ```
- This is the only endpoint that still uses nimtable-service credentials

### Error Handling

| Polaris Response | Nimtable Behavior |
|------------------|-------------------|
| 401 Unauthorized | Return 401 ("session expired, please refresh") |
| 403 Forbidden | Return 403 (filtered out in UI) |
| No Polaris principal | `/api/me` returns `{ roles: [], catalogs: [] }`, data endpoints return empty results |

## Frontend Changes

### Identity & Auth Context

- Remove `auth-context.tsx` (JWT-based), replace with `user-context.tsx`
- New context calls `GET /api/me` on app load
- No login page — OAuth2 proxy redirects to Azure AD automatically
- Logout = redirect to `/oauth2/sign_out`

### Settings/Profile Page (`/settings/account`)

Reworked to show (read-only):
- User's name and email (from Azure AD token claims)
- List of Polaris principal roles (e.g., "iceberg-admin", "personal-christopher-loumeau-owner")
- Summary of accessible catalogs
- No edit capability — roles managed via iceberg-admin

### Data Browsing

- `CatalogExplorer`, `NamespacesContent`, `TablesContent` — no filtering code changes needed; Polaris returns only what the user can see
- Empty state messaging: "No namespaces available. Not seeing what you expect? Contact your admin to request access."

### Catalog Management

- Gate "add catalog" / "delete catalog" buttons on whether the user has an admin-level role (e.g., `iceberg-admin` in their roles from `/api/me`)
- Soft UI gate — backend enforcement is separate

## Deployment Changes

### Nimtable Backend (`exos-chronos-infra-apps`)

- Add `POLARIS_MGMT_CLIENT_ID` and `POLARIS_MGMT_CLIENT_SECRET` env vars sourced from the `polaris-nimtable-credentials` Kubernetes secret (nimtable-service principal credentials, created by Polaris bootstrap job)
- Add `POLARIS_BASE_URL` env var: `http://polaris.polaris.svc.cluster.local:8181` (catalog API) and `POLARIS_MGMT_URL`: `http://polaris.polaris.svc.cluster.local:8181` (management API, same host)
- These are used only for `/api/me` Management API calls

### Nimtable Web

- Remove `ADMIN_USERNAME`, `ADMIN_PASSWORD`, `JWT_SECRET` env vars
- Remove `DATABASE_URL` and Postgres-related env vars from the web pod
- Keep `JAVA_API_URL` pointing to the backend

### OAuth2 Proxy

- No changes needed (already configured correctly)

### Nimtable Postgres

- Still needed for catalog metadata (Ebean `Catalog` entity in backend)
- Prisma user/role/profile tables become unused — can be dropped or left

### Polaris

- No changes needed
- `nimtable-service` principal + `nimtable-viewer` role already exists
- MIXED auth mode already accepts Azure AD tokens

### iceberg-admin

- No changes needed
- `principals.yaml` + `roles.yaml` remain the source of truth
