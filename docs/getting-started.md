# Getting started

This guide runs Branch Hub on your machine, either as a full Docker Compose stack or with the API and the SPA running locally. Run Docker Compose and git from the repository root, Gradle from `backend/`, and npm from `frontend/`.

## Prerequisites

| Tool | Needed for |
| ---- | ---------- |
| Docker with Compose v2 | The full stack, and the backend integration tests (Testcontainers) |
| JDK 25 | Running or testing the API outside Docker (`./gradlew`) |
| Node.js 26 and npm | Running or testing the SPA outside Docker |

## Run the full stack with Docker Compose

1. Create your local configuration:

   ```bash
   cp .env.example .env
   cp monitoring/alertmanager/alertmanager.local.yml.example monitoring/alertmanager/alertmanager.local.yml
   cp monitoring/alertmanager/discord-webhook-url.example monitoring/alertmanager/discord-webhook-url
   ```

   - In `.env`, set `JWT_SECRET` (at least 32 characters) and `APP_SUPER_ADMIN_PASSWORD`. Both are required.
   - `.env` points Alertmanager to the two local files above. Both are gitignored. Put a Discord webhook URL in `discord-webhook-url` if you want alerts in Discord; without one, alerts still fire, but nothing is delivered.

2. Build and start everything:

   ```bash
   docker compose up -d --build
   docker compose ps          # wait until the services report "healthy"
   ```

   `--build` rebuilds the `app` and `web` images. If you did not change any code, `docker compose up -d` is enough.

3. Open the SPA at `http://127.0.0.1:18090` and log in (see [Default login](#default-login)).

Useful commands:

```bash
docker compose logs -f web app    # follow the SPA and API logs
docker compose down               # stop the stack, keep the data
docker compose down -v            # stop the stack and delete the database volume
```

The Compose project is named `branch-hub`, so containers are `branch-hub-*` and the database volume is `branch-hub_postgres-19-data`.

## Ports and URLs

Every host port is bound to `127.0.0.1` and sits in the Branch Hub block 18090–18099, so nothing is reachable from the LAN. On a remote server, reach them through SSH port forwarding (VS Code forwards them for you).

| Host port | Variable | Service | Notes |
| --------- | -------- | ------- | ----- |
| 18090 | `WEB_PORT` | SPA (`web`, Nginx) | Browser entry point. Nginx proxies `/api`, `/swagger-ui`, `/v3/*` and `/actuator/health` to `app`, so the browser stays same-origin and needs no CORS setup. Every other `/actuator/*` path returns 404. |
| 18091 | `API_PORT` | API (`app`, Spring Boot) | Direct access for Postman, `curl`, Swagger UI (`/swagger-ui.html`), Actuator, `npm run openapi:generate` and the `npm start` proxy. |
| 18092 | `GRAFANA_PORT` | Grafana | Dashboard `/d/branch-hub-observability`. Login with `GF_SECURITY_ADMIN_USER` / `GF_SECURITY_ADMIN_PASSWORD` from `.env` (anonymous Viewer on the prod overlay). |
| 18093 | `PROMETHEUS_PORT` | Prometheus | Scrapes `app:8080` on the Compose network, not the host port. |
| 18094 | `ALERTMANAGER_PORT` | Alertmanager | Silences. |
| 18095 | `POSTGRES_PORT` | PostgreSQL | For `psql`, DBeaver and `bootRun` from the host. Inside the Compose network it is `postgres:5432`. |
| none | | Kafka, Blackbox exporter | Kafka advertises `kafka:9092`, which does not resolve from the host. Only Prometheus calls the Blackbox exporter. |

18096–18099 are free and reserved for Branch Hub. The compose file holds the defaults; set a variable in `.env` only to override one.

## Database URLs

The database is `branchhub`, with user `branchhub` (password `branchhub` in `.env.example`). Which URL to use depends on where the API runs:

| API runs… | `DB_URL` |
| --------- | -------- |
| In Docker Compose (service `app`) | `jdbc:postgresql://postgres:5432/branchhub` (the default in `.env.example`) |
| On your machine (Gradle or IDE), using the Compose Postgres | `jdbc:postgresql://localhost:18095/branchhub` (Compose maps `127.0.0.1:18095` to 5432) |

**Upgrading from PostgreSQL 18:** version 19 does not start on a volume that version 18 created, so the stack now uses a new volume, `branch-hub_postgres-19-data`. Compose does not touch the old one, `branch-hub_postgres-data`. Choose one:

- **Start from an empty database:** run `docker compose up -d --build`. Flyway creates the schema, and the API creates the super admin again.
- **Keep your data:** copy it from the old volume before the API starts for the first time, or Flyway creates the tables first and the restore stops. Use your own user and database if you changed them in `.env`.

  ```bash
  docker compose down                 # without -v
  # Dump the old volume with a temporary PostgreSQL 18
  docker run -d --rm --name branch-hub-pg18 -v branch-hub_postgres-data:/var/lib/postgresql postgres:18
  until docker exec branch-hub-pg18 pg_isready -U branchhub -d branchhub; do sleep 1; done
  (umask 077 && docker exec branch-hub-pg18 pg_dump -U branchhub -d branchhub -Fc > ~/branch-hub-pg18.dump)
  docker stop branch-hub-pg18
  # Restore it into the new volume, then start the rest
  docker compose up -d --wait postgres
  docker exec -i branch-hub-postgres pg_restore -U branchhub -d branchhub --exit-on-error < ~/branch-hub-pg18.dump
  docker exec branch-hub-postgres psql -U branchhub -d branchhub -c ANALYZE
  docker compose up -d --build
  ```

  The dump holds emails and password hashes. When the new stack works, delete it, and delete the old volume with `docker volume rm branch-hub_postgres-data`.

**Upgrading from a database Hibernate created:** Flyway now owns the schema. A database from before that change has tables but no `flyway_schema_history`, so Flyway refuses to migrate it and the API does not start. Run `docker compose down -v` once and start again; this deletes local data only, and the super admin is seeded again at startup.

**Upgrading from the old ports:** before the 18090–18095 block, the stack published 8080, 8081, 5433, 9092, 9090, 9093, 9115 and 3000 on all interfaces. Remove any `WEB_PORT=8080` / `API_PORT=8081` lines from your `.env`, run `docker compose up -d` to recreate the containers, and update your SSH port forwards and database clients.

**Upgrading an older checkout:** before the rename to Branch Hub, the database had a different name and user. Update the `POSTGRES_*` and `DB_*` lines in your `.env` to match `.env.example`, then start from an empty volume with `docker compose down -v`. Older checkouts had no Compose project name, so Compose used the folder name; if those containers are still running, remove them first with `docker compose -p <folder-name> down -v`. This deletes local data only; the super admin is seeded again at startup.

## Default login

On startup the API creates a `SUPER_ADMIN` from `.env` if no account with that email exists yet. With the values from `.env.example`:

| Field | Value |
| ----- | ----- |
| Email | `admin@example.com` (`APP_SUPER_ADMIN_EMAIL`) |
| Password | `Admin_ChangeMe_2026!` (`APP_SUPER_ADMIN_PASSWORD`) |

If you changed `APP_SUPER_ADMIN_EMAIL` or `APP_SUPER_ADMIN_PASSWORD`, use your values. Login uses these two variables only.

## Troubleshooting

**Login returns `422 Unprocessable Content` with "Invalid credentials".** The API rejected the email or password. Check that:

- `APP_SUPER_ADMIN_PASSWORD` in `.env` has no quotes around it and no trailing spaces.
- You restarted the `app` container after changing `.env` (`docker compose up -d app`).
- The account did not already exist with an older password. The super admin is only created when no account with that email exists, so changing the password in `.env` does not update an existing account. To start over, run `docker compose down -v` (this deletes local data).

**A container stays `unhealthy`.** Check its logs with `docker compose logs <service>`. `kafka` and `blackbox` have no healthcheck, so they only show `Up`.

## Run without Docker

Day-to-day development runs `npm start` and, when needed, `./gradlew bootRun` on your machine against the stack's host ports. Run the API and the SPA on your machine, and use the Compose Postgres container as the database.

1. Start only PostgreSQL:

   ```bash
   docker compose up -d postgres
   ```

2. Start the API on port 8080 (from `backend/`):

   ```bash
   export DB_URL=jdbc:postgresql://localhost:18095/branchhub
   export DB_USERNAME=branchhub DB_PASSWORD=branchhub
   export JWT_SECRET='a-local-secret-of-at-least-32-characters'
   export APP_NOTIFICATIONS_ENABLED=false     # no Kafka: turns off the outbox relay and the consumer
   ./gradlew bootRun
   ```

   - The Compose Kafka advertises itself as `kafka:9092`, which only resolves inside the Compose network. `APP_NOTIFICATIONS_ENABLED=false` lets the API run without it; branch writes still save their outbox events.
   - Flyway creates the tables on startup, and Hibernate only validates them.
   - On the server, the stack's API already uses port 8080 inside its container only, so host port 8080 is free for `bootRun`. Use the stack's database user and password if they are not the `.env.example` defaults.

3. Start the SPA (from `frontend/`):

   ```bash
   npm ci
   npm start
   ```

   Open `http://localhost:4200`. The dev server proxies `/api` to `http://localhost:18091`, the API of the Compose stack. To use the API from step 2 instead, change `target` in `frontend/proxy.conf.json` to `http://localhost:8080` (do not commit that change).

   If the stack runs the prod overlay, its refresh cookie is `Secure`. Browsers still keep it on `http://localhost:4200` and `http://127.0.0.1:18090`, because they treat `localhost` and `127.0.0.1` as secure contexts. Any other plain-HTTP origin, such as a LAN IP, cannot keep the session.

## Run the tests

```bash
# Backend (from backend/). Every Spring context test uses a shared Testcontainers PostgreSQL, so Docker must be running.
./gradlew clean test

# Frontend unit tests and production build (from frontend/)
npm test
npm run build

# End-to-end smoke tests against the running Compose stack (from frontend/)
# E2E_BASE_URL defaults to http://localhost:18090
E2E_PASSWORD='<your APP_SUPER_ADMIN_PASSWORD>' npm run test:e2e:smoke
E2E_PASSWORD='<your APP_SUPER_ADMIN_PASSWORD>' npm run test:e2e:admin-smoke
```

nginx limits logins to 10 per minute, with a burst of 5. If you repeat the suites quickly and a login fails with "Too many requests", wait a minute.

The opt-in Alertmanager test sends a real alert to your Discord webhook:

```bash
RUN_ALERTMANAGER_TEST=true ./gradlew test --tests AlertmanagerDiscordIntegrationTest
```

## Continuous integration

GitHub Actions checks every pull request and every push to `main`. The workflows are in `.github/workflows/`.

| Check | What it does | Required to merge |
| ----- | ------------ | ----------------- |
| `backend` | `./gradlew clean test --rerun` on Java 25, with Testcontainers | Yes |
| `frontend` | `npm ci`, production build and unit tests on Node 26. Fails on high and critical vulnerabilities in production packages, and shows the full `npm audit` report in the job summary | Yes |
| `config` | Validates the dev and prod Compose setups, the Prometheus config with its alert rules, and the Alertmanager config | Yes |
| `e2e` | Starts the stack with Compose, checks that `openapi.generated.ts` matches the API, runs both Playwright smoke suites, and checks the login limit and the security headers of nginx | Yes |
| `analyze` (CodeQL) | Security scan of the Java and TypeScript code, also every Monday. Results are in the Security tab | No |

The `main-protection` ruleset requires a pull request with the four checks green. The repository admin can bypass it in an emergency. The ruleset knows the checks by job name, so renaming a job means updating the ruleset too.

## Publish a release

1. In a pull request, move the `Unreleased` content of [CHANGELOG.md](../CHANGELOG.md) under a new `## vX.Y.Z` heading, and leave an empty `## Unreleased` on top. Preview the notes from the repository root:

   ```bash
   .github/scripts/changelog-section.sh vX.Y.Z
   ```

2. Merge the pull request, then tag the merge commit:

   ```bash
   git switch main && git pull
   git tag -a vX.Y.Z -m "vX.Y.Z"
   git push origin vX.Y.Z
   ```

The `Release` workflow creates the GitHub Release with that section as its notes. It fails if the tagged commit is not on `main`, or if the changelog has no section for the tag. It does not deploy anything: see [Deploy a new version](#deploy-a-new-version).

## Server mode: the prod overlay

The server runs one stack, the published one, on the prod overlay (`docker-compose.prod.yml`). It is served at `https://code-branchhub.jotaeme.dev` (SPA, `/api`, Swagger) and `https://code-branchhub-grafana.jotaeme.dev` (Grafana) through the `server-tuf` Cloudflare Tunnel.

**Prerequisite:** the external `edge` Docker network must exist. The `jotaeme-ingress` stack creates it and runs `cloudflared` on it. On a machine without it, run `docker network create edge` before using the overlay.

On the server, `.env` holds the prod values (start from `.env.prod.example` and replace every `ChangeMe` value) and sets `COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml`. A plain `docker compose up -d --build` then always deploys the overlay, so dev settings can never replace the public demo:

```bash
cp .env.prod.example .env           # on the server; then replace every ChangeMe value
cp monitoring/alertmanager/discord-webhook-url.example monitoring/alertmanager/discord-webhook-url   # put the real webhook in it
docker compose up -d --build
docker compose config | grep SPRING_PROFILES_ACTIVE   # docker,prod
```

On another machine, run the overlay explicitly with `docker compose --env-file .env.prod -f docker-compose.yml -f docker-compose.prod.yml up -d --build`.

What the overlay changes:

- `web` and `grafana` also join the `edge` network, so `cloudflared` reaches them by container name. Every other service stays on the private Compose network.
- `app` runs the `docker,prod` profiles with a `Secure` refresh cookie and Swagger on. Actuator exposes `health,info,prometheus` and is open on the private network so Prometheus can scrape it; Nginx serves only `/actuator/health` publicly.
- Grafana allows anonymous `Viewer` access with the login form and sign-up disabled. The admin account stays configured for `grafana-cli` through `docker exec`.
- Alertmanager reads the real Discord webhook from `monitoring/alertmanager/discord-webhook-url`.

### Deploy a new version

Merging to `main` does not change the published demo. Deploy by hand, on the server, once CI is green on `main`:

```bash
git switch main && git pull
docker compose up -d --build --wait
```

- The demo runs from the same checkout used for development. `docker compose up --build` publishes whatever is checked out, so run it only from a clean `main`.
- Compose does not notice changes inside the mounted files of `monitoring/`. If the pull changed any, also run `docker compose restart prometheus alertmanager blackbox grafana`.
- **For `v1.4.0`:** first set `JWT_EXPIRATION_SECONDS=900` in the server's `.env`. An old `3600` there wins over the new default.
- Then check both public hostnames.

To go back to an earlier release, check out its tag and build again. This does not undo database migrations, and versions before `v1.3.1` use the old PostgreSQL 18 volume:

```bash
git switch --detach vX.Y.Z
docker compose up -d --build --wait
```

Versions before `v1.4.0` run on the newer schema, because Flyway ignores the migrations it does not know and `V2` only adds tables. Set `JWT_EXPIRATION_SECONDS=3600` in `.env` for them. Everyone logs in again.

## Next steps

- [Architecture](architecture.md)
- [Backend README](../backend/README.md) and [frontend README](../frontend/README.md)
- [Security notes](security.md)
- [Maintenance](maintenance.md)
- [Postman collection](postman/branch-hub.postman_collection.json)
