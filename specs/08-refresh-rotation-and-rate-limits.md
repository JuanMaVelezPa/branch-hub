# SPEC 08 — Refresh token rotation and rate limits

> **Status:** Implemented
> **Depends on:** SPEC 02, SPEC 04, SPEC 05, SPEC 06
> **Date:** 2026-12-29
> **Objective:** Make every login session revocable on the server, with single-use refresh tokens, limit the requests that one IP can send to the published API, and send the security headers on every page.

The number 08 was first planned for continuous deployment, which was discarded before it had a spec. The mentions of SPEC 08 in SPEC 06 and SPEC 07 refer to that plan.

## Why this spec exists

This is the first part of IAM3. State on 2026-12-29:

- **A copied refresh token works for 14 days, and renews itself.** It is a JWT that the server does not record. `POST /auth/refresh` returns a new one, but the old one stays valid.
- **Logout does not close the session.** It only deletes the cookie of that browser.
- **A disabled account keeps its session.** `RefreshTokenUseCase` checks that the user exists, not that it is enabled.
- **Reloading the page asks for the password again**, even with a valid cookie. The access token lives in memory, and the SPA does not renew it at startup.
- **Nothing limits requests.** `docs/security.md` lists it as an accepted gap of the public demo.
- **The SPA is served without its security headers.** `location /` and the static files location in `nginx.conf` have their own `add_header`, so nginx drops the CSP and the other headers of the server block. Only the API and Swagger send them.

The nginx changes were tried in temporary `nginx:1.30-alpine` containers before writing this spec:

| Trial | Result |
| --- | --- |
| 8 logins in a row from one `CF-Connecting-IP` | 6 pass, then `429` |
| A login from another `CF-Connecting-IP`, right after | Passes |
| The login path with an encoded letter (`%6cogin`) | `429`: it does not avoid the limit |
| 60 parallel requests to `/api/v1/branches` | 41 pass, 19 get `429` |
| `error_page 429` with a named location | Answers `application/problem+json` with `Retry-After` |
| `add_header_inherit merge` at server level | `/`, `/login`, a `.css` file and `/api/` send the four headers, and keep their own `Cache-Control` |

## Scope

**In:**

- **Sessions in PostgreSQL:** two tables, `iam_refresh_session` and `iam_refresh_token`, in a new Flyway migration.
- **Single-use refresh tokens**, with a 10-second margin and reuse detection.
- **Logout revokes the session.** A disabled account cannot renew.
- **Durations:** access token 15 minutes, refresh token 14 days, and at most 30 days per session.
- **SPA:** restore the session on reload, and handle `429`.
- **Limits per IP in `frontend/nginx.conf`**, for auth and for the rest of `/api/`.
- **Security headers** on every answer of nginx: CSP, `X-Content-Type-Options`, `Referrer-Policy` and `Permissions-Policy`. Their values do not change.
- **Metric** `app_auth_refresh_total`.
- **Release `v1.4.0`.**
- **Docs:** `README.md`, `backend/README.md`, `frontend/README.md`, `docs/architecture.md`, `docs/getting-started.md`, `docs/security.md`, `docs/roadmap/status.md`, `docs/roadmap/evolution.md`, `docs/roadmap/auth-platform.md`, `CLAUDE.md` and `CHANGELOG.md`.

**Out of scope (for future specs):**

- A list of sessions or devices, and "log out everywhere". The tables of this spec prepare for it.
- MFA and security emails, the rest of IAM3.
- Revoking an access token before it expires.
- Limits per account, CAPTCHA, and rules in the Cloudflare panel.
- Limits on Grafana, Swagger, static files and host port 18091.
- A Grafana panel or an alert for the new metric.
- A stricter CSP, HSTS or any new security header.

## Data model

### Migration `V2__refresh_sessions.sql`

```sql
CREATE TABLE iam_refresh_session (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES iam_user (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,   -- created_at + 30 days, never extended
    revoked_at TIMESTAMPTZ,
    revoked_reason VARCHAR(20)         -- LOGOUT, REUSE, USER_DISABLED
);

CREATE TABLE iam_refresh_token (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES iam_refresh_session (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE,   -- SHA-256, hex
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ
);

CREATE INDEX iam_refresh_session_user_idx ON iam_refresh_session (user_id);
CREATE INDEX iam_refresh_session_expires_at_idx ON iam_refresh_session (expires_at);
CREATE INDEX iam_refresh_token_session_idx ON iam_refresh_token (session_id);
```

- One login creates one session. Each renewal adds a token to it.
- The refresh token is no longer a JWT. It is 32 random bytes from `SecureRandom`, in base64url. The database only keeps its hash.
- The access token stays a JWT, with the same claims.

### Renewal rules

`POST /api/v1/auth/refresh` finds the token by its hash, locks the session row, and applies the first rule that matches:

| # | Case | Result | `reason` in the metric |
| --- | --- | --- | --- |
| 1 | No cookie | `401` | `missing` |
| 2 | Unknown token | `401` | `unknown` |
| 3 | Session already revoked | `401` | `revoked` |
| 4 | Token or session expired | `401` | `expired` |
| 5 | Account disabled | Revoke the session (`USER_DISABLED`), `401` | `disabled` |
| 6 | Used more than 10 seconds ago | Revoke the session (`REUSE`), log a warning with the session and user ids, `401` | `reused` |
| 7 | Used 10 seconds ago or less | New tokens, `200`. `used_at` does not change | `grace` |
| 8 | Not used | Mark it as used, new tokens, `200` | `none` |

- **The revocation must be committed even though the answer is `401`.** The persistence port returns a result and never throws for these cases, because an exception would roll the revocation back.
- Every `401` has the same `detail`, `Invalid or expired refresh token`, except the missing cookie, which keeps its current text. The reason goes only to the metric and the log.
- A `401` also deletes the cookie.
- The new token and its cookie last 14 days, or until the session expires if that is sooner.
- A locked account (too many failed logins) can still renew. Otherwise, anyone could close the session of another user by failing logins.
- `POST /auth/logout` revokes the session of the cookie (`LOGOUT`) and always answers `204`, even with no cookie or an unknown token.
- Each login first deletes every session whose `expires_at` has passed. Its tokens go with it, so no scheduled job is needed.

### Configuration

| Property | Variable | Default |
| --- | --- | --- |
| `security.jwt.expiration-seconds` | `JWT_EXPIRATION_SECONDS` | `900` (was `3600`) |
| `security.jwt.refresh-expiration-seconds` | `JWT_REFRESH_EXPIRATION_SECONDS` | `1209600` (no change) |
| `security.jwt.refresh-session-max-seconds` | `JWT_REFRESH_SESSION_MAX_SECONDS` | `2592000` |
| `security.jwt.refresh-reuse-grace-seconds` | `JWT_REFRESH_REUSE_GRACE_SECONDS` | `10` |

`JWT_EXPIRATION_SECONDS` also changes in `.env.example`, `.env.prod.example` and `docker-compose.yml`.

### Metric

`app_auth_refresh_total{outcome, reason}`. `outcome` is `success` or `failure`, and `reason` is the last column of the table above.

### Limits in nginx

| Zone | Path | Rate per IP | Burst |
| --- | --- | --- | --- |
| `login` | `= /api/v1/auth/login` | 10 per minute | 5 |
| `session` | `= /api/v1/auth/refresh` and `= /api/v1/auth/logout` | 30 per minute | 10 |
| `api` | the rest of `/api/` | 10 per second | 40 |

```nginx
# frontend/nginx.conf, target shape
set_real_ip_from 10.0.0.0/8;
set_real_ip_from 172.16.0.0/12;
set_real_ip_from 192.168.0.0/16;
real_ip_header CF-Connecting-IP;

limit_req_zone $binary_remote_addr zone=login:1m rate=10r/m;
limit_req_status 429;
```

- Every `limit_req` uses `nodelay`: a request passes at once or gets a `429`, and never waits in a queue.
- `cloudflared` sends the visitor's address in `CF-Connecting-IP`. nginx only trusts it from private networks, where `cloudflared` runs.
- Without that header (`http://127.0.0.1:18090`, CI), every request counts for the address of the Docker gateway.
- The auth locations need the same proxy headers as `/api/`. Declare them once at server level, not three times.

nginx writes the `429` itself, as Problem Details:

```json
{
  "type": "https://api.branch-hub/errors/429",
  "title": "Too Many Requests",
  "status": 429,
  "detail": "Too many requests. Wait a moment and try again.",
  "timestamp": "2026-12-29T20:30:00-05:00"
}
```

It has a `Retry-After: 10` header. It has no `instance`, because nginx cannot escape the path safely inside JSON.

### Security headers in nginx

One line at server level, next to the current `add_header` lines:

```nginx
add_header_inherit merge;
```

Each location then adds its own headers to those of the server, instead of replacing them. It needs nginx 1.29.3 or newer, and the image is 1.30.

### SPA

- New key `branch-hub.session.v1` in `localStorage`, with the value `1`. It only says that a session may exist, so a visitor who never logged in does not send a renewal that fails. It holds no token.
- Login sets it. Logout and a `401` on renewal remove it.

| Situation | Behavior |
| --- | --- |
| Startup with the key | One renewal before the first route. If it works, the visitor stays on the same page. |
| Startup, renewal answers `401` | Remove the key and go to the login page, with no error message. |
| Startup, renewal answers `429`, fails, or takes over 5 seconds | Go to the login page and keep the key, so the next reload tries again. |
| Renewal during use answers `401` | As today: clear the session and show "session expired". |
| Renewal during use answers `429`, `5xx` or has no network | Keep the session. The original request fails with that error, not with its `401`. |
| `429` on login | Show a translated message on the form, in `en` and `es`. |
| `429` on any other request | The error state of each page, with the same translated message. |

- Startup and the interceptor share the single renewal in flight, so they never send two at once.
- After a restore, the account menu takes the email from `GET /api/v1/me`, because only the login form knows it today.

### API contract

No path, request or `200` body changes. `openapi.generated.ts` must stay the same.

### Files

| Area | Files |
| --- | --- |
| Migration | `backend/src/main/resources/db/migration/V2__refresh_sessions.sql` (new) |
| Application | `RefreshTokenUseCase`, `AuthenticateUserUseCase`, a new `LogoutUseCase`, a new `RefreshSessionPort` and its result model, `TokenProviderPort` (loses the refresh methods), `UserAccount` (gains `enabled`) |
| Infrastructure | JPA entities, repositories and adapter for the two tables, `JwtTokenService`, `JwtProperties`, `JpaUserDirectoryAdapter`, `AppMetrics`, `ApplicationUseCaseConfig` |
| REST | `AuthController` |
| SPA | `auth.service.ts`, `refresh.interceptor.ts`, `auth-error.interceptor.ts`, `http-error.ts`, `app.config.ts`, the `en` and `es` dictionaries, a new session restore service |
| nginx and CI | `frontend/nginx.conf`, `.github/workflows/ci.yml` |

## Implementation plan

Steps marked *(owner)* are run by the owner. Claude proposes the exact commands. The work goes in two pull requests, merged in this order with the four required checks green:

| Pull request | Steps | Branch |
| --- | --- | --- |
| A. Session rotation and restore | 1 to 4 | `spec-08-refresh-rotation-and-rate-limits` |
| B. Rate limits, security headers, docs and release notes | 5 to 8 | `spec-08-rate-limits` |

1. **Tables and persistence.** Add `V2`, the JPA entities, `RefreshSessionPort` and its adapter, with integration tests for each renewal rule and for two renewals at the same time. Nothing uses it yet. Check: `./gradlew clean test` passes.
2. **Rotation in the API.** Connect login, refresh and logout to the port. Remove the refresh JWT. Add the metric, the new properties and the 15-minute default. Check: integration tests through HTTP for rotation, margin, reuse, logout and disabled account.
3. **Errors on renewal in the SPA.** Move the single renewal in flight to a shared service. Only a `401` ends the session. Check: unit tests for `401`, `429` and network failure.
4. **Restore on reload.** Add the `localStorage` key, the renewal at startup and the email from `/me`. Extend the Playwright smoke suite: log in, reload, and stay on the dashboard. Check: `e2e` passes.
5. **Limits in nginx.** Add the real IP, the three zones and the `429` answer. Add the translated message to the SPA. Check: `docker compose up -d --build --wait web` in CI works, and both Playwright suites pass with the limits on.
6. **Limit check in CI.** After the Playwright suites, a step in `e2e` sends 8 logins with one `CF-Connecting-IP` and expects at least one `429` with `application/problem+json`. Then it sends one login with another address and expects it not to be `429`. Check: the step passes, and fails if the `login` zone is removed.
7. **Security headers.** Add `add_header_inherit merge`. Until now the browser never applied the CSP to the SPA, so check that it blocks nothing: the Playwright smoke suites fail if the console reports a CSP violation. A step in `e2e` checks the four headers on `/`, on a `.js` file and on a `429`. Check: `e2e` passes, and fails without the new line.
8. **Docs and release notes.** Update the docs listed in Scope:
   - `docs/security.md`: the session model, the limits, and remove "No rate limit" from the known gaps. State that the CSP now reaches the SPA.
   - `docs/roadmap/status.md`: record this spec, and note that the number 08 was reused.
   - `docs/roadmap/evolution.md`: `v1.4.0` opens IAM3 and does not close it.
   - `CHANGELOG.md`: a `## v1.4.0` section, which warns that everyone must log in again.
9. *(owner)* **Deploy.** Set `JWT_EXPIRATION_SECONDS=900` in the server's `.env`, then follow [Deploy a new version](../docs/getting-started.md#deploy-a-new-version). Check the acceptance criteria on `https://code-branchhub.jotaeme.dev`, with the browser console open to see any CSP violation.
10. *(owner)* **Publish `v1.4.0`.** Tag the deployed commit and push the tag.

**Rollback:** check out `v1.3.1`, set `JWT_EXPIRATION_SECONDS=3600`, and build again. Flyway ignores a migration newer than the ones it knows, and `V2` only adds tables, so the old version runs on the new schema. Everyone logs in again.

## Acceptance criteria

**Sessions:**

- [x] A renewal returns a refresh token different from the one sent.
- [x] A token used more than 10 seconds ago gets a `401`, and the newest token of that session stops working too.
- [x] Reuse in one session does not close another session of the same user.
- [x] Two renewals at the same time with the same token both answer `200`.
- [x] After logout, the previous cookie gets a `401` on `/auth/refresh`.
- [x] `/auth/logout` answers `204` with no cookie.
- [x] A disabled account gets a `401` on `/auth/refresh`, and enabling it again does not bring that session back.
- [x] A session older than 30 days cannot renew, even if it was used the day before.
- [x] The database has no refresh token in clear text.
- [x] The access token expires 900 seconds after it is issued, also on the published demo.
- [x] `/actuator/prometheus` shows `app_auth_refresh_total` with its `outcome` and `reason`.

**SPA:**

- [x] Reloading `/branches` with a valid session stays on `/branches`, and the account menu shows the email.
- [x] A visitor who never logged in sends no request to `/auth/refresh`.
- [x] A `429` or a network failure on renewal does not log the user out.
- [x] A `429` on login shows a message in the active language.
- [x] The `en` and `es` dictionaries have the same keys.

**Limits:**

- [x] The seventh login in a row from one IP gets a `429` with `application/problem+json` and `Retry-After`.
- [x] At that moment, another IP can still log in on the published demo.
- [x] Browsing every page of the SPA at normal speed produces no `429`.
- [x] Both Playwright suites pass with the limits on.
- [x] `openapi.generated.ts` does not change.

**Security headers:**

- [x] `/`, `/login`, a `.js` file, `/api/v1/public/demo` and a `429` send the four headers.
- [x] `/` keeps `Cache-Control: no-cache, no-store, must-revalidate`, and static files stay `immutable`.
- [ ] Login, dashboard, branches, admin and profile show no CSP violation in the console, in CI and on the published demo.
  - Met in CI, not on the demo. Cloudflare Web Analytics adds `static.cloudflareinsights.com/beacon.min.js` to the page, and the CSP blocks it. Nothing else is blocked on login, dashboard, branches and profile.
  - Accepted by the owner on 2026-12-29: Web Analytics stays on for `jotaeme.dev`, and the demo sends no statistics. Allowing that script in the CSP goes in its own spec.
- [x] Swagger still loads through `web`.

**Closure:**

- [x] `./gradlew clean test`, `npm test` and the four required checks pass.
- [x] `docs/security.md` no longer lists the missing rate limit as a known gap.
- [x] The tag `v1.4.0` has a GitHub Release whose notes equal its section of `CHANGELOG.md`.

## Decisions taken and discarded

**Chosen by the owner:**

- **One spec with two pull requests**, over two specs. Both parts protect the same endpoints and share docs, and each one can be reverted alone.
- **Reuse closes only that session**, over every session of the user. The demo account is shared, so one visitor could log out all the others.
- **A 10-second margin**, over strict single use with Web Locks. It covers two tabs and lost responses. A stolen token also works during those seconds.
- **Limits in nginx**, over a Spring filter or Cloudflare rules. No new dependency, the abuse stops before the API, and CI tests it.
- **15 minutes and a 30-day maximum**, over keeping one hour with no maximum. A revoked session loses its access sooner, and a stolen one always ends.
- **Limits on auth and on the whole API**, over auth only. The general limit also slows down mass creation of branches in the demo.
- **Restore on reload in this spec**, over leaving it for later. Without it, the 14-day cookie only helps while the tab stays open.
- **The security headers fix in pull request B**, over its own spec. That pull request already changes `nginx.conf`.
- **`v1.4.0`**, over `v1.3.2` or no release. There is a migration and a visible change.

**Chosen while writing, to confirm on review:**

- **Random token stored as a hash**, over a JWT with an id. The server must look it up anyway, so signed claims add nothing.
- **Everyone logs in again after the deploy**, over accepting old JWT cookies for 14 days. Accepting them would keep the gap open.
- **A row lock on the session**, over optimistic retries. Two renewals of one session run one after the other.
- **Delete expired sessions on login**, over a scheduled job. It is one indexed `DELETE`, and scheduling depends on other features being on.
- **A `localStorage` key**, over always trying to renew. The cookie is `HttpOnly`, so the SPA cannot see it, and each anonymous visit would send a failed request.
- **A locked account can renew**, so the lockout cannot be used to log someone out.
- **`add_header_inherit merge`**, over repeating the four headers in each location. A new location cannot forget them.
- **No alert on reuse.** On a public demo, anyone can trigger it.

## Identified risks

| Risk | Mitigation |
| --- | --- |
| The revocation on reuse is rolled back together with the `401` | The port returns a result instead of throwing. A test reads the database after the `401`. |
| People behind one shared IP reach the login limit | The burst allows 6 logins at once, and the message says to wait. The values are three lines in `nginx.conf`. |
| A visitor forges `CF-Connecting-IP` to avoid the limit | Cloudflare overwrites it, and no port of `web` is public. Another container on `edge` could forge it, and they all belong to the owner. |
| An attacker with an IPv6 range uses many addresses | Accepted. The lockout still protects each account, except the demo one, whose password is public. |
| The renewal at startup delays the first page | It only runs with the key present, and it stops after 5 seconds. |
| A thief who renews first makes the owner's token look reused | This is the expected result: the session closes for both. |
| The server's `.env` keeps `3600` | Step 9 changes it, and an acceptance criterion checks it on the demo. |
| The CSP blocks something in the SPA, now that the browser applies it | The Playwright suites check the console before the merge. Removing one line turns it off. |
| Cloudflare adds a script to the page and the CSP blocks it | CI cannot see this. Step 9 checks the console on the public address. |
| nginx restarts and forgets its counters | Accepted. They only cover seconds or minutes. |

## What is **not** in this spec

- List of sessions and "log out everywhere".
- MFA, security emails and CAPTCHA.
- Revoking access tokens before they expire.
- Limits per account, or on Grafana, Swagger and static files.
- A stricter CSP, HSTS or any new security header.

Each one of those, if it lands, goes in its own spec.
