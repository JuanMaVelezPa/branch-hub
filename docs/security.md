# Security guide — learning by layer (backend vs frontend)

This document explains **what “security” means** in a full-stack SPA + API setup, how it maps to **project phases**, and what is **already in place** vs **common misconceptions** (minification, obfuscation).

For delivery status, see [roadmap/status.md](roadmap/status.md).

---

## 1) Where the project stands (so you do not mix phases)

| Layer | Phase (roadmap) | Status for the *current* product goal |
|-------|-----------------|----------------------------------------|
| **Backend** | **B1** + **B2** (API maturity + auth/ops) | **Done** for branch API + JWT/cookie auth. **IAM** persistence and admin APIs: see [status.md — IAM](roadmap/status.md#iam-implementation-and-gaps-this-repo). |
| **Frontend** | **F1** (first slice) | **Done**: login, paged list, create branch, i18n, OpenAPI typings, tests, smoke. |
| **Frontend** | **F2** (second slice) | **Done**: branch detail, update, deactivate in the UI (API from **B1**). |
| **Frontend** | **H1** (hardening) | **Done**: `POST /api/v1/auth/refresh` via **`refreshInterceptor`** (cookie + `HttpBackend`); **CSP** and related headers on **`frontend/nginx.conf`**; FOUC script in **`public/theme-init.js`** for strict `script-src 'self'`. |
| **Full stack** | **IAM1–IAM2** (identity + admin platform) | **Largely done**; **`GET /api/v1/me`** + SPA **`/me`** shipped; other gaps (self-service OAuth, change-password, …) are listed in [status.md](roadmap/status.md). |

**Branch CRUD** in the browser is complete with **F2**. Further security work is **IAM waves** (MFA, session list, recovery, OAuth, …) per [evolution.md](roadmap/evolution.md).

---

## 2) Internationalization — do we use Angular Translate / ngx-translate?

**No.** This repo does **not** use:

- **`@ngx-translate/core`** (third-party runtime i18n), or  
- **Angular’s built-in compile-time i18n** (`$localize`, translation XLF files, `@angular/localize`).

Instead, the SPA uses a small in-house **`I18nService`** (`frontend/src/app/core/i18n/i18n.service.ts`) with static dictionaries for **`en`** and **`es`**, plus persistence of the chosen locale via **`UserPreferencesService`**.

**Trade-offs (learning note):**

| Approach | Good for | This repo |
|----------|----------|-----------|
| Custom service + dictionaries | Small, fixed set of strings; full control; no extra deps | **Chosen** |
| `@ngx-translate` | Large apps, lazy-loaded JSON, dynamic language packs | Not used |
| Angular `$localize` | Best for build-per-locale, SEO, strict message extraction | Not used |

---

## 3) Production frontend builds — minification and bundles

**Minification and bundling are already enabled** for production.

- `npm run build` uses the **production** configuration by default (`angular.json`: `defaultConfiguration: "production"`).
- That turns on **optimization** (including **script minification** and **style minification**), **output hashing** for cache busting, and replaces `environment.ts` with `environment.prod.ts`.

So you do **not** need a separate “minify step”: the Angular CLI handles it.

**What minification is *not*:** it does **not** hide business logic or secrets. It only reduces size and renames local symbols inside bundles. Anyone can still read and debug minified JavaScript in the browser.

---

## 4) “Obfuscate / encode the code to keep it secret”

**Frontend code is always public** to the user’s browser. **Obfuscation** (tools that mangle names and control flow) is **not** a security control:

- It may slow down casual reading; it does **not** stop a determined reviewer.
- **Secrets must never live in the SPA** (API keys, JWT signing keys, DB passwords). If it ships to the browser, assume it can be extracted.

**Real controls** are on the **server** and **transport**: HTTPS, authentication, authorization, input validation, rate limits, secure cookies, CSP headers, etc.

---

## 5) Security topics by phase — **backend**

Aligned with [roadmap/backend.md](roadmap/backend.md).

### Backend Phase 1 (API maturity)

| Topic | Why it matters |
|-------|----------------|
| **Consistent errors (e.g. Problem Details)** | Clients and operators can handle failures without leaking stack traces inappropriately. |
| **Validation on input** | Never trust the network; reject bad data at the boundary. |
| **OpenAPI in sync with behavior** | Reduces “surprise” integrations and security gaps from undocumented endpoints. |
| **Pagination / limits** | Reduces abuse and accidental overload (`max size` on lists). |

### Backend Phase 2 (security & reliability)

| Topic | Why it matters |
|-------|----------------|
| **JWT access token (short-lived) in response body** | SPA keeps it in **memory** (not `localStorage` as the default pattern here). |
| **Refresh token in HttpOnly cookie** | Reduces XSS exfiltration compared to storing refresh tokens in JS-accessible storage. Each token works once, and the server can revoke it: see [Login sessions](#login-sessions-spec-08). |
| **`Secure` / `SameSite` cookie flags** (as appropriate) | Mitigates cookie theft and CSRF in combination with same-site or CSRF strategies. |
| **Authorization matrix** | Ensures only allowed roles hit `/api/v1/branches/**`. |
| **Secrets via env / config** | `JWT_SECRET`, `APP_SUPER_ADMIN_PASSWORD`, etc. — never committed. |
| **Observability & alerts** | Detect attacks and failures (abuse patterns, dependency outages). |

*Concrete behavior for this repo:* see [backend/README.md](../backend/README.md) (security matrix, auth endpoints).

---

## 6) Security topics by phase — **frontend**

Aligned with [roadmap/frontend.md](roadmap/frontend.md).

### Frontend **F1** — first slice (done)

| Topic | Why it matters |
|-------|----------------|
| **HTTPS in real deployments** | Stops token and cookie interception on the network. |
| **`withCredentials` + same-origin proxy in dev** | Cookies behave consistently with how the browser scopes them. |
| **Access token in memory only** | Reduces persistence window for XSS (still: XSS is a serious problem; avoid untrusted HTML). |
| **Route guards** | Prevents unauthenticated navigation to protected screens. |
| **Central HTTP errors / user feedback** | Avoids silent failures and encourages consistent handling of `401` / validation errors. |
| **No secrets in `environment.prod.ts`** | Only **public** config (e.g. API base URL). |

### Frontend **F2** (done) and beyond

| Topic | Why it matters |
|-------|----------------|
| **Authorize actions in UI** | Hide/disable buttons the user cannot perform — **but** the backend must still enforce (UI is not security). |
| **Confirm destructive actions** (e.g. deactivate) | **F2**: DaisyUI **modal** + `PATCH .../deactivate` (no native `window.confirm`); backend remains authoritative. |
| **`POST /api/v1/auth/refresh` (silent renewal)** | **H1**: `refreshInterceptor` retries the failed request once after a new access token; uses **`HttpBackend`** so refresh does not recurse; **`authErrorInterceptor`** still handles final `401` (logout + toast). Only a `401` on the refresh ends the session; a `429`, a `5xx` or a network failure does not. |
| **Content Security Policy (CSP)** | **H1**: Nginx `web` sends CSP + `nosniff` + `Referrer-Policy` + `Permissions-Policy` on every answer, the SPA included. Until `v1.4.0`, only the API and Swagger sent them, because a location with its own `add_header` drops the inherited ones; **`style-src 'unsafe-inline'`** kept for Tailwind/Daisy patterns — tighten over time if you move to stricter styling. |

---

## 7) Cross-cutting production checklist (high level)

| Area | Action |
|------|--------|
| **Transport** | TLS everywhere; HSTS where applicable. |
| **Cookies** | `Secure`, `HttpOnly`, sensible `SameSite`; correct path/domain. |
| **Headers** | CSP, `X-Content-Type-Options`, `Referrer-Policy`, etc. (often on **Nginx** `web` service). |
| **CORS** | In Docker, UI hits same origin via proxy; direct API access is for tools — keep rules explicit if you expose API to other origins. |
| **Dependencies** | Dependabot alerts, `npm audit` in CI, and a [monthly review](maintenance.md). |
| **Rate limiting / WAF** | Done in nginx, per IP: see [Rate limits](#rate-limits-spec-08). |

---

### CSRF protection of the auth endpoints

CSRF is when another page makes your browser send a request with your cookies, without you knowing. Only the auth endpoints use a cookie (`refresh` and `logout`). Everything else needs a JWT in the `Authorization` header, which a browser never adds by itself.

- **`SameSite=Lax`** on the refresh cookie stops a `POST` from other sites. It does not stop other `jotaeme.dev` subdomains, because they count as the same site.
- **`Sec-Fetch-Site`** closes that gap. Browsers send this header themselves and a page cannot change it. `POST /api/v1/auth/**` answers 403 unless its value is `same-origin` (`CrossOriginAuthRequestMatcher`).
- **Without the header, the request passes:** it comes from curl, Postman or another client that is not a browser. A browser that does not send it (Safari before 16.4) still has the `SameSite=Lax` protection.
- If another endpoint starts to authenticate with a cookie, add it to the matcher.

### Login sessions (SPEC 08)

Two tokens with two jobs. The **access token** is a 15-minute JWT that travels in every request and is checked without the database, so it cannot be revoked. The **refresh token** is used rarely, so the server looks it up each time and can revoke it.

- **One login, one session**, in `iam_refresh_session`. It lasts at most 30 days, even if it is used every day. A refresh token lasts 14 days.
- **Each refresh token works once.** A renewal returns a new one. If a used token comes back, someone may have copied it, so the server closes that session, and only that one: the demo account is shared, and one visitor must not log out the others.
- **A margin of 10 seconds.** Two tabs can renew at the same time, and an answer can get lost. A stolen token also works during those seconds.
- **Only the SHA-256 is stored.** The token is 32 random bytes, so a leaked database gives no usable token.
- **Logout and a disabled account close the session on the server.** An access token that was already issued still works until it expires, 15 minutes at most.
- **A locked account can still renew.** Otherwise, anyone could log a user out by failing logins on purpose.
- **The client never learns why a token was rejected.** The reason goes to `app_auth_refresh_total`, and a reuse also writes a warning in the log.
- **In the browser**, `localStorage` has `branch-hub.session.v1 = 1`, which only says that a session may exist. It holds no token.

### Rate limits (SPEC 08)

nginx counts the requests of each IP and answers `429` with `Retry-After` before they reach the API.

| Path | Rate per IP | Burst |
| --- | --- | --- |
| `/api/v1/auth/login` | 10 per minute | 5 |
| `/api/v1/auth/refresh` and `/api/v1/auth/logout`, together | 30 per minute | 10 |
| The rest of `/api/` | 10 per second | 40 |

- **The visitor's IP** comes from `CF-Connecting-IP`, which Cloudflare writes. nginx only trusts it from private networks, where `cloudflared` runs. Another container on `edge` could forge it, and they all belong to the owner.
- **Without that header** (`http://127.0.0.1:18090`), every request counts for the address of the Docker gateway.
- **People behind one shared IP** share its limits. An attacker with many IPv6 addresses avoids them; the lockout still protects each account, except the demo one.
- **Not limited:** Grafana, Swagger, static files and host port 18091. The counters start from zero when nginx restarts.

### Checks in CI (SPEC 06)

- **CodeQL** scans our Java and TypeScript code on every pull request, on every push to `main` and every Monday, because new queries can find problems in old code. It is not a required check. Review its findings in the Security tab.
  - On a pull request, CodeQL can leave out problems in lines the pull request does not change. The full list is the one of `main`.
- **`npm audit --omit=dev`** reports known vulnerabilities in the production npm packages, in the summary of the `frontend` job. High and critical ones make the job fail, so they block the merge. Lower ones are only reported.
- **Dependabot alerts** report known vulnerabilities between reviews. Dependabot opens no pull requests; [maintenance.md](maintenance.md) explains what to do with an alert.
- **`e2e`** fails if nginx stops limiting logins, if an answer loses a security header, or if the browser reports a CSP violation (SPEC 08).
- **Least privilege:** the workflows get a read-only token. Only `analyze` can write security results, and only `release` can write to the repository.
- **No secrets to steal:** no workflow uses a repository secret, `pull_request_target` or a self-hosted runner, so a pull request from a fork gets neither credentials nor access to the server.

---

## 8) What is public on the published demo, and why

The server runs the prod overlay behind the `server-tuf` Cloudflare Tunnel. Cloudflare terminates TLS; `cloudflared` reaches containers by name on the external `edge` network. No host port is used for public traffic.

| Public URL | Served by | What a visitor can reach | Why |
|------------|-----------|--------------------------|-----|
| `https://code-branchhub.jotaeme.dev` | `branch-hub-web` (Nginx) | The SPA, `/api/**` (same rules as everywhere: login and `GET /api/v1/public/demo` are public, the rest needs a JWT), Swagger UI and `/v3/api-docs`, and `/actuator/health` | The project exists to show the code and the API. Swagger on the same origin means "Try it out" needs no CORS. |
| `https://code-branchhub-grafana.jotaeme.dev` | `branch-hub-grafana` | Every dashboard, read-only, as anonymous `Viewer`; no login form, no sign-up | Show the observability stack. On its own host so a Grafana XSS cannot call `/api/v1/auth/refresh` with the SPA's refresh cookie, and the SPA's strict CSP needs no exceptions. |

What stays private:

- **The API container** is not on `edge`. Nginx returns 404 for every `/actuator/*` path except `health`, so `prometheus`, `metrics` and `env` are reachable only on the private Compose network, where Prometheus scrapes them.
- **PostgreSQL, Kafka, Prometheus, Alertmanager and the Blackbox exporter** are not on `edge`. Their host ports (when they have one) are bound to `127.0.0.1` in the block 18090–18095, for the owner over SSH.
- **Secrets** live in the server's `.env` and in the gitignored `discord-webhook-url`; `.env.prod.example` holds placeholders only.

Transport and cookies: the refresh cookie is `Secure` and `HttpOnly` on the prod overlay. Nginx forwards the `X-Forwarded-Proto: https` that `cloudflared` sends, so Spring builds `https://` URLs (for example the Swagger server URL). Browsers treat `localhost` and `127.0.0.1` as secure contexts, so the owner can still log in on `http://127.0.0.1:18090`.

### The public demo account (SPEC 05)

Visitors can sign in with a shared demo account. Its email and password are public on purpose: `GET /api/v1/public/demo` (no auth) returns them and the login page shows them. The endpoint answers 404 Problem Details unless `DEMO_ENABLED=true`, so only the published server shows them.

- **Role: `APP_ADMIN` only.** It can list, read, create, update and deactivate branches. It cannot reach `/api/v1/admin/**` (403) or the `/admin` pages, cannot delete anything (branches have no delete), and cannot change its password (there is no self-service password change). The demo user must never get another role: the seed creates it with `APP_ADMIN` alone and the weekly reset puts its roles back to exactly `{APP_ADMIN}`.
- **Weekly reset** (`DEMO_RESET_CRON` / `DEMO_RESET_ZONE`, default Saturdays 10:00 `America/Bogota`). In one transaction it deletes every `branch`, `outbox_event` and `processed_event` row, inserts the 12 sample branches, and restores the demo user (enabled, password from `.env`, unlocked, `{APP_ADMIN}`). It writes rows directly and publishes nothing to Kafka. It never touches the SUPER_ADMIN, other users, roles or `iam_audit_log`. On a fresh volume (empty `branch` table) it also runs once at startup.
- **No login lockout for the demo email.** The lockout protects against password guessing, and this password is public, so it would only let one visitor lock everyone else out for 15 minutes. Failed logins for the demo email are not counted while the demo is on; every other account keeps the lockout.
- **The real demo password lives only in the server `.env`.** `.env.prod.example` holds a placeholder. With `DEMO_ENABLED=true`, a blank `DEMO_USER_EMAIL` or `DEMO_USER_PASSWORD` stops the API at startup.

Known gaps, accepted for now:

- **Demo vandalism and spam writes.** Any visitor can rename or add branches (offensive names stay until the next reset), and a slow script could create many branches in a week. The rate limit slows it down and the weekly reset clears them; moderation is a future spec.
- **One CSP error in the console.** Cloudflare Web Analytics is on for `jotaeme.dev` and adds its script to the SPA, where the CSP blocks it. The app is not affected, and the demo sends no statistics.
- **Grafana data is public.** Panels show service up/down and request rates, never secrets. New panels must keep it that way.

---

## 9) What to learn next (suggested order)

1. Tighten **CSP** further (hashes/nonce, drop `'unsafe-inline'` for styles if you can).  
2. **HSTS**, **COOP** / **COEP** (only with full audit — can break third-party scripts).  
3. **New backend or domain features** — new row in [status.md](roadmap/status.md) + threat model.

---

[← Documentation index](README.md) · [Roadmap overview](roadmap/overview.md) · [Status](roadmap/status.md)
