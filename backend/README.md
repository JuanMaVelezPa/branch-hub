# Backend — Branch Hub API

Spring Boot **4** service (Java **25**, Gradle) for Branch Hub. Clean Architecture under `dev.jotaeme.branchhub`: `domain` ← `application` ← `infrastructure` / `entrypoints` (see [architecture](../docs/architecture.md)).

**Monorepo:** run Docker Compose and Git commands from the **repository root** unless noted. Gradle output lives in `backend/build/` (standard for this module).

## What this demonstrates

- JWT auth, refresh cookie, Problem Details (RFC 7807)
- Transactional outbox + Kafka, retries, DLT, idempotent consumer
- JSON logging + `transactionId`, Prometheus metrics, Grafana dashboards

## Tech stack

- Java 25, Spring Boot 4.2 (Jackson 3), Gradle 9
- PostgreSQL, Flyway, Spring Security
- Apache Kafka, Micrometer, Actuator

## Database migrations (Flyway)

Schema changes live **in this module** next to the code that uses them — same repo, same review, same CI. Configuration: `spring.flyway.locations=classpath:db/migration` in `application.properties`.

Flyway owns the schema. `spring-boot-starter-flyway` runs the scripts on every startup, in every profile, and Hibernate only checks the entities against the result (`spring.jpa.hibernate.ddl-auto=validate`). A mismatch stops the app at startup.

The schema starts from a single baseline, `V1__init_schema.sql` (branches, the transactional outbox and IAM). **It is frozen:** every later change is a new `V2__…`, `V3__…` script, never an edit to `V1`.

| Location | Role |
|----------|------|
| `src/main/resources/db/migration/` | SQL scripts Flyway applies on startup (PostgreSQL). |

### Versioned migrations (`V__`)

- **Naming:** `V{version}__{short_description}.sql` — e.g. `V2__add_user_roles.sql`. Use a **single increasing version** per new file (integer or with underscores per [Flyway rules](https://documentation.red-gate.com/flyway)).
- **Executed once** per database; Flyway records them in `flyway_schema_history`.
- **Do not edit** a `V*` script that has already been applied in **shared** environments (dev/staging/prod). Fix forward with a **new** `V*` migration (`ALTER`, `DROP`, data backfill, etc.). Editing old files is only safe on **throwaway local DBs** before anyone else applies them.

### Repeatable migrations (`R__`)

- **Naming:** `R__{name}.sql` — re-run when the file **checksum** changes (e.g. redefine a `VIEW` or `FUNCTION`).
- Use for definitions that are **idempotent** and fully replaced each time, not for one-off data fixes.

### What to put in one file

- Prefer **one migration per coherent change** (feature or ticket): e.g. new tables + indexes + FKs needed together. Splitting “one table per file” is optional; splitting unrelated changes into one giant file hurts review.
- **Tables, indexes, constraints:** usual content of `V__` scripts.
- **Functions, triggers:** same folder; order matters — create tables in an earlier `V` than triggers that reference them. For frequently edited routines, consider `R__` if appropriate.

### PostgreSQL notes

- There are no Oracle-style **packages**; use **schemas** (`CREATE SCHEMA`) or clear naming under `public`.
- Do not use **`IF NOT EXISTS`** in `V__` scripts: a versioned script runs exactly once, so a guard only hides a broken history.

### Tests and local dev

- Every test that starts a Spring context extends `support/AbstractPostgresIntegrationTest`. It starts **one** `postgres:19.0` Testcontainers container for the whole `./gradlew test` run and wires it in with `@ServiceConnection`. Flyway builds the schema on that database, and `ddl-auto=validate` checks it, so the tests run on the same schema as the app. There is no H2.
- **Docker must be running** for `./gradlew test`.
- Tests share one database. A test that writes rows deletes the rows of its tables in `@BeforeEach`; it never creates tables.
- `FlywayMigrationIntegrationTest` checks that version `1` is applied and that every app table exists.

## Run with Docker (full stack)

From **repo root**:

```bash
cp .env.example .env
cp monitoring/alertmanager/alertmanager.local.yml.example monitoring/alertmanager/alertmanager.local.yml
cp monitoring/alertmanager/discord-webhook-url.example monitoring/alertmanager/discord-webhook-url
docker compose up -d --build
```

Configure `JWT_SECRET`, `APP_SUPER_ADMIN_PASSWORD`, and (optional) Discord webhook per root `.env.example`. Full guide, including the database URLs and troubleshooting: [docs/getting-started.md](../docs/getting-started.md).

**URLs (Docker Compose on the host).** Every host port is bound to `127.0.0.1` in the block 18090–18095; override one with its variable in `.env`. The full table is in [docs/getting-started.md](../docs/getting-started.md#ports-and-urls).

| Service | Host port | Notes |
|--------|-----------|--------|
| **`web`** (Nginx + Angular) | **18090** (`WEB_PORT`) | Browser entry. Proxies `/api`, `/swagger-ui`, `/v3/*` and `/actuator/health` to `app` so the UI keeps a single origin. Other `/actuator/*` paths return 404. |
| **`app`** (Spring Boot) | **18091** (`API_PORT`) | Direct API: Postman, `curl`, Swagger UI at http://127.0.0.1:18091/swagger-ui.html, Actuator, etc. |
| Grafana | 18092 (`GRAFANA_PORT`) | Dashboard `branch-hub-observability` (folder **Branch Hub**). |
| Prometheus | 18093 (`PROMETHEUS_PORT`) | Job **`branch-hub-api`** scrapes **`app:8080`** on the Compose network (not via the host port). |
| Alertmanager | 18094 (`ALERTMANAGER_PORT`) | Silences. |
| PostgreSQL | **18095** (`POSTGRES_PORT`) | Database `branchhub`, user `branchhub`. For psql, DBeaver and `bootRun` from the host (`DB_URL=jdbc:postgresql://localhost:18095/branchhub`). Inside the Compose network the hostname is `postgres:5432`. |

Kafka and the Blackbox exporter have no host port: Kafka advertises `kafka:9092`, which does not resolve from the host.

Separate images: **`app`** is built from `backend/` (Spring Boot only); **`web`** from `frontend/` (Angular production build + `nginx` image with `nginx.conf`).

## Prod overlay (the published stack)

The server runs `docker-compose.prod.yml` on top of the base file; its `.env` sets `COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml`, so a plain `docker compose up -d` deploys it. Elsewhere, from the **repo root**:

```bash
cp .env.prod.example .env.prod
docker compose --env-file .env.prod -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

The `prod` profile on its own disables Swagger, exposes only `health,info` and hides health details. The overlay then sets, for `app`:

- `SECURITY_COOKIES_SECURE=true` (the refresh cookie gets `Secure`).
- `SPRINGDOC_API_DOCS_ENABLED` / `SPRINGDOC_SWAGGER_UI_ENABLED=true`: Swagger is published on purpose at `https://code-branchhub.jotaeme.dev/swagger-ui.html`.
- `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,info,prometheus` and `APP_SECURITY_ACTUATOR_PUBLIC=true`, so Prometheus scrapes over the private network. The API is not on the `edge` network and Nginx serves only `/actuator/health` publicly.
- The `DEMO_*` variables from `.env` (all off when unset). See [Public demo](#public-demo).

It requires the external `edge` network. See [docs/getting-started.md](../docs/getting-started.md#server-mode-the-prod-overlay).

## Architecture

| Layer | Responsibility |
|-------|----------------|
| `domain` | Entities and core rules |
| `application` | Use cases, ports |
| `infrastructure` | DB, Kafka, security, observability |
| `entrypoints` | REST controllers |

**Branch flow:** controller → use case → persist `branch` + `outbox_event` → relay publishes to Kafka → consumer idempotent via `processed_event`.

## Security (learning index)

Phase-aligned notes (Problem Details, JWT + refresh cookie, what minification does *not* do, CSP, etc.): [**docs/security.md**](../docs/security.md).

## Security matrix (summary)

- Public: `/api/v1/auth/**`, `GET /api/v1/public/demo`, Swagger/OpenAPI (off in the `prod` profile, turned back on by the prod overlay), `GET /actuator/health`, `GET /actuator/info`
- Optional public: `/actuator/metrics/**`, `/actuator/prometheus` (`APP_SECURITY_ACTUATOR_PUBLIC`; through `web`, Nginx still returns 404 for every actuator path except health)
- **SUPER_ADMIN:** `/api/v1/admin/**` (users, roles, **audit log** `GET /api/v1/admin/audit-logs`)
- **SUPER_ADMIN / APP_ADMIN:** `/api/v1/branches/**`
- **Authenticated (any role):** `GET /api/v1/me` (current user profile: id, email, roles, …)
- Other routes: authenticated

Spring does **not** serve the static UI; the **`web`** container (Nginx) does on host port **18090**. The API is also reachable **directly** on host port **18091** (`127.0.0.1` only) for tools.

**Auth:** login sets HttpOnly refresh cookie; access token in response body (SPA keeps it in memory). `POST /api/v1/auth/logout` revokes the session, clears the refresh cookie and always answers `204`. A browser request to `POST /api/v1/auth/**` from another origin gets a `403` ([why](../docs/security.md#csrf-protection-of-the-auth-endpoints)).

### Refresh sessions

Each login opens a session in `iam_refresh_session`, and each renewal adds a token to it in `iam_refresh_token`. The tokens are random, work once, and only their SHA-256 is stored. `RefreshSessionPort` is the contract, and `JpaRefreshSessionAdapter` applies the rules. The model and its reasons are in [docs/security.md](../docs/security.md#login-sessions-spec-08).

| Property | Variable | Default |
| --- | --- | --- |
| `security.jwt.expiration-seconds` | `JWT_EXPIRATION_SECONDS` | `900` (15 minutes) |
| `security.jwt.refresh-expiration-seconds` | `JWT_REFRESH_EXPIRATION_SECONDS` | `1209600` (14 days) |
| `security.jwt.refresh-session-max-seconds` | `JWT_REFRESH_SESSION_MAX_SECONDS` | `2592000` (30 days) |
| `security.jwt.refresh-reuse-grace-seconds` | `JWT_REFRESH_REUSE_GRACE_SECONDS` | `10` |

Compose only passes `JWT_EXPIRATION_SECONDS` to the container. To change another one there, add it to `docker-compose.yml`.

### IAM bootstrap (local)

On startup, the backend can seed a first **SUPER_ADMIN** account (if missing) so a fresh install is usable without manual SQL. The account is only created when no user with `APP_SUPER_ADMIN_EMAIL` exists.

- **Enable/disable:** `APP_IAM_BOOTSTRAP_ENABLED` (default `true`)
- **Seed email:** `APP_SUPER_ADMIN_EMAIL` (default `admin@example.com`)
- **Seed password:** `APP_SUPER_ADMIN_PASSWORD` (default `Admin_ChangeMe_2026!`)

For production, treat this as a **break-glass** path: rotate secrets and restrict access to env/config.

## Public demo

A public `APP_ADMIN` account for visitors of the published site (SPEC 05; the why is in [docs/security.md §8](../docs/security.md#the-public-demo-account-spec-05)). Everything is off by default.

| Property | Env var | Default | Meaning |
|----------|---------|---------|---------|
| `app.demo.enabled` | `DEMO_ENABLED` | `false` | Seeds the demo user, serves `GET /api/v1/public/demo`, exempts the demo email from the lockout |
| `app.demo.user.email` | `DEMO_USER_EMAIL` | (blank) | Demo login; required when enabled |
| `app.demo.user.password` | `DEMO_USER_PASSWORD` | (blank) | Demo password, public by design; required when enabled |
| `app.demo.grafana-url` | `DEMO_GRAFANA_URL` | (blank) | Grafana link on the login card; blank hides it |
| `app.demo.reset.enabled` | `DEMO_RESET_ENABLED` | `false` | Scheduled reset and startup seed; requires `app.demo.enabled=true` |
| `app.demo.reset.cron` | `DEMO_RESET_CRON` | `0 0 10 * * SAT` | Spring cron (seconds first); weekly, Saturdays 10:00 |
| `app.demo.reset.zone` | `DEMO_RESET_ZONE` | `America/Bogota` | Time zone of the cron |

A blank email or password with the demo on, or the reset on with the demo off, fails startup with a message that names the variable.

- **Demo user:** `DemoUserBootstrapRunner` creates it after `IamBootstrapRunner` when no account has that email: verified, enabled, role `APP_ADMIN` only. An existing account is left alone; the reset repairs it.
- **Endpoint:** `GET /api/v1/public/demo` (`permitAll`) → `200 {email, password, grafanaUrl}` (`grafanaUrl` is `""` when unset), or `404` Problem Details when the demo is off.
- **Reset:** `ResetDemoDataUseCase` (ports `DemoDataPort`, `DemoSampleDataPort`; one transaction set where the bean is wired). It deletes all `processed_event`, `outbox_event` and `branch` rows, inserts the 12 branches from `src/main/resources/demo/demo-branches.csv` (`BR-001`…`BR-012`, 2 inactive), and restores the demo user (enabled, env password, `failed_login_count=0`, `locked_until=NULL`, roles exactly `{APP_ADMIN}`; recreated if missing). Plain JDBC, no domain events, nothing sent to Kafka.
- **Scheduler:** `DemoDataResetScheduler` runs the reset on the cron, and once on `ApplicationReadyEvent` only if `branch` is empty (a redeploy keeps the day's changes). It enables scheduling itself, so it does not depend on `app.notifications.enabled`. One INFO line per reset (`Demo data reset completed: trigger=scheduled|startup branches=12 durationMs=…`) or ERROR with the cause; a failure never stops the app.
- **Metric:** `app_demo_resets_total{outcome="success|failure"}`.

## Pagination (standard for list endpoints)

`GET /api/v1/branches?page=0&size=10` returns `content`, `totalElements`, `page`, `size`, `totalPages`. Defaults `page=0`, `size=10`, max `size=100`. Optional `sort=property,asc|desc` (allowed fields are per resource).

**Layers (reuse for new aggregates):**

| Piece | Role |
|-------|------|
| `PageRequestParams` | HTTP query (`page`, `size`, `sort`) with Bean Validation |
| `PaginationBinding` | Maps to application `PageQuery` + resource `SortPolicy` |
| `PageQuery` / `SortOrder` / `SortPolicy` | Framework-agnostic pagination in `application.common.pagination` |
| `PageSlice` → `PageResult` | Repository slice → use case result; `PageMapper` → `PagedResponse` |
| `SpringPageRequests` | `PageQuery` → Spring `PageRequest` (infrastructure only) |

Each new list defines a `SortPolicy` (default + allowed JPA names), e.g. `BranchListPagination.SORT_POLICY`. The SPA sends `sort` aligned with that contract.

## Problem Details (errors)

Handled errors use `application/problem+json`-style bodies (`type`, `title`, `status`, `detail`, `instance`, `timestamp` as ISO-8601, optional `errors`).

## Metrics (examples)

`outbox_lag`, `failed_notifications_total`, `app_auth_login_total`, `app_auth_refresh_total` (renewals by `outcome` and `reason`; no dashboard panel or alert yet), `app_branch_command_total`, `app_iam_admin_action_total`, `app_use_case_duration`, `app_outbox_publish_total`, `app_notification_consumer_total`, `app_demo_resets_total` (only when the demo reset is on; no dashboard panel or alert yet).

## Alerting

Prometheus rules (group `branch-hub-alerts`) → Alertmanager → Discord (see `monitoring/`). Alerts include API down (`BranchHubApiDown`), restart loops (`BranchHubApiFlapping`), Kafka/Postgres, outbox lag, consumer DLT, etc.

## Tests

From **`backend/`**, with Docker running (Spring context tests use a shared Testcontainers PostgreSQL, see [Tests and local dev](#tests-and-local-dev)):

```bash
./gradlew clean test
```

Every distinct test configuration (`@DynamicPropertySource`, `@MockitoBean`, …) is a cached Spring context with its own Hikari pool against the one shared container, so the test `application.properties` caps the pool at 4 connections to stay under PostgreSQL's `max_connections`. Prefer the default configuration when a test does not need its own.

In CI, the `backend` job runs `./gradlew clean test --rerun` on every pull request. `--rerun` matters because the Gradle build cache is on: without it, unchanged code reuses the last result and no test runs. A failed run uploads the reports as the `backend-test-reports` artifact.

Windows: `gradlew.bat`. Optional:

```bash
RUN_ALERTMANAGER_TEST=true ./gradlew test --tests AlertmanagerDiscordIntegrationTest
```

## Layout

```text
backend/
  src/main/java/dev/jotaeme/branchhub/
  src/main/resources/db/migration/   # Flyway SQL (see "Database migrations")
  build.gradle
  Dockerfile    # Spring Boot only (compose: build.context ./backend)
```

## Related docs

- [Project README (root)](../README.md)
- [Getting started](../docs/getting-started.md)
- [Architecture](../docs/architecture.md)
- [Documentation index — roadmap & Postman](../docs/README.md)
- [Frontend](../frontend/README.md)
