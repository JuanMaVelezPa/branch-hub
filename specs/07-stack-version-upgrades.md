# SPEC 07 — Stack version upgrades

> **Status:** Implemented
> **Depends on:** SPEC 02, SPEC 04, SPEC 06
> **Related:** SPEC 08 (continuous deployment, planned)
> **Date:** 2026-12-29
> **Objective:** Move the whole stack to current, supported versions through three pull requests, deploy them to the published demo in a single cutover, and leave a monthly routine that keeps them current.

## Why this spec exists

SPEC 06 split this work out and gave it a safety net. State on 2026-12-29:

- Spring Boot 4.0 loses support on 2026-12-31. nginx 1.27, Prometheus 2.54 and Grafana 11.2 are also behind the supported releases.
- `npm audit` reports 56 vulnerabilities, 6 of them in production dependencies.
- Nothing warns about an outdated or vulnerable dependency between reviews.

The main upgrades were tried in temporary copies before writing this spec. The results shape the plan:

| Trial | Result |
| --- | --- |
| Spring Boot 4.2.1, springdoc 3.3.1, Gradle 9.9.4 | Does not compile: Boot 4.2 no longer brings Jackson 2 to the compile classpath. |
| The same, with Jackson 2 added by hand, on PostgreSQL 19.0 | The 101 backend tests pass. Flyway 12.11 warns that PostgreSQL 19 is newer than the version it was verified with. |
| Angular 22, TypeScript 6.0, Vitest 5, jsdom 31 | Builds, the 62 unit tests pass and `npm audit` reports 0. It needs an `override` for `openapi-typescript`. The initial bundle is 610 kB, over the 600 kB warning. |
| `postgres:19.0` on a volume created by `postgres:18` | The container refuses to start. |
| `promtool` 3.17.0 and `amtool` 0.35.1 on the committed files | Both accept them. |
| `wget` in the new Prometheus, Alertmanager, blackbox, Grafana and nginx images | Present, so the health checks can still call it. |

Not tried yet: both Playwright suites, the API with Jackson 3, the API against Kafka 4.4, and the dashboard in Grafana 13.

## Scope

**In:**

- **Version changes** listed in [Target versions](#target-versions).
- **Jackson 3 migration** of the five backend files that import Jackson 2.
- **CI:** Node 26, every job of the three workflows on `ubuntu-26.04`, and a blocking `npm audit` for high and critical vulnerabilities in production dependencies.
- **PostgreSQL 18 to 19** on the published demo, with a dump and a restore into a new volume.
- **One cutover** of the published demo, after every pull request is merged.
- **Monthly review:** a checklist in `docs/maintenance.md`, plus Dependabot **alerts**, which open no pull requests.
- **Release `v1.3.1`.**
- **Docs:** `README.md`, `backend/README.md`, `frontend/README.md`, `docs/README.md`, `docs/architecture.md`, `docs/getting-started.md`, `docs/security.md`, `docs/roadmap/status.md`, `docs/roadmap/evolution.md`, `CLAUDE.md` and `CHANGELOG.md`.

**Out of scope (for future specs):**

- Image publishing and automatic deployment (SPEC 08).
- Dependabot or Renovate pull requests.
- A Java upgrade. Java 25 is the current LTS and stays.
- TypeScript 7. Angular 22 requires `>=6.0 <6.1`.
- New features of the upgraded tools: Angular APIs, Grafana features, native histograms.
- Named volumes for Kafka and Prometheus.
- Replacing `openapi-typescript` or `@tanstack/angular-query-experimental`.
- Prettier, lint and coverage checks.

## Data model

This feature adds no migration and no table. `V1__init_schema.sql` does not change.

### Target versions

| Piece | From | To | Where |
| --- | --- | --- | --- |
| Spring Boot | 4.0.5 | 4.2.1 | `backend/build.gradle` |
| springdoc-openapi | 3.0.3 | 3.3.1 | `backend/build.gradle` |
| Gradle | 9.1.0 | 9.9.4 | Gradle wrapper, `backend/Dockerfile` |
| Angular, CLI and build | 21.2 | 22.3 | `frontend/package.json` |
| TypeScript | 5.9 | `~6.0.3` | `frontend/package.json` |
| Vitest, jsdom | 4.1, 29 | 5.1, 31.3 | `frontend/package.json` |
| Playwright | 1.59.1 | 1.66.1 | `frontend/package.json` |
| Overpass font | 5.3 | 6.0 | `frontend/package.json` |
| Tailwind, DaisyUI, TanStack Query, PostCSS, Prettier, `tslib` | current minor | latest in the same major | `frontend/package.json` |
| Node | 22 | 26 (`node:26-bookworm-slim`) | `frontend/Dockerfile`, `ci.yml` |
| nginx | `1.27-alpine` | `1.30-alpine` | `frontend/Dockerfile` |
| Kafka | 3.8.0 | 4.4.0 | `docker-compose.yml` |
| Prometheus | v2.54.1 | v3.13.7 (LTS) | `docker-compose.yml` |
| Alertmanager | v0.28.1 | v0.35.1 | `docker-compose.yml` |
| blackbox exporter | v0.25.0 | v0.30.0 | `docker-compose.yml` |
| Grafana | 11.2.2 | 13.4.1 | `docker-compose.yml` |
| PostgreSQL | `18` | `19.0` | `docker-compose.yml`, `AbstractPostgresIntegrationTest` |
| Runner | `ubuntu-24.04` | `ubuntu-26.04` | `ci.yml`, `codeql.yml`, `release.yml` |

- `jjwt` 0.13.0, `logstash-logback-encoder` 9.0, the dependency management plugin 1.1.7, `openapi-typescript` 7.13.0 and `rxjs` 7.8.2 are already the latest compatible versions.
- If a newer **patch** exists when a step starts, use it. A newer minor or major needs a change to this table.

### Configuration changes

```yaml
# docker-compose.yml, target shape
services:
  postgres:
    image: postgres:19.0
    volumes:
      - postgres-19-data:/var/lib/postgresql
volumes:
  postgres-19-data:
```

```json
// frontend/package.json, target shape
"overrides": {
  "openapi-typescript": { "typescript": "$typescript" }
}
```

- The old volume, `branch-hub_postgres-data`, is no longer declared. Compose does not delete it, so it is the rollback copy.
- The `initial` budget warning in `angular.json` goes from `600kB` to `650kB`. The `1.2MB` error stays.

### API behavior change

`SecurityConfig` writes the `401` and `403` Problem Details with a hand-made Jackson 2 mapper, which prints `timestamp` as a number. Jackson 3 prints it as an ISO-8601 string. This is a deliberate fix.

## Implementation plan

Steps marked *(owner)* are run by the owner. Claude proposes the exact commands. Steps 1 to 5 form three pull requests, merged in this order with the four required checks green:

| Pull request | Steps | Branch |
| --- | --- | --- |
| A. Frontend and CI | 1 and 3 | `spec-07-stack-version-upgrades` |
| B. Backend | 2 | `spec-07-backend` |
| C. Infrastructure, PostgreSQL 19, routine and release notes | 4 and 5 | `spec-07-infra-postgres` |

Step 3 comes right after step 1, before step 2. Every point below keeps its own commit, so one can be reverted alone.

**Until step 6, do not run `docker compose up` on the server.** The checkout there also serves the published demo, and `main` will be ahead of what is deployed.

1. **Security patches (pull request A).** Run `npm update` in `frontend/`, inside the current majors. Check: `npm audit --omit=dev` reports 0, and the build and unit tests pass.
2. **Backend (pull request B).** One commit for each point:
   1. Upgrade the Gradle wrapper and the `backend/Dockerfile` image.
   2. Upgrade Spring Boot and springdoc, and move to Jackson 3 (`tools.jackson`) in the same commit, because the code does not compile without it. Delete `JacksonConfig`, and inject the `JsonMapper` that Boot configures into `SecurityConfig` and `HrBranchNotificationConsumer`. Update `BranchFlowIntegrationTest` and `HrBranchNotificationConsumerTest`.
   3. Add a test that checks the ISO-8601 `timestamp` of a `401` and a `403`.
   4. Fix the deprecated calls that `-Xlint:deprecation` reports, starting with `JdbcDemoDataAdapter`.
   5. Regenerate `openapi.generated.ts` with `OPENAPI_SPEC_URL` pointing to a `bootRun` of the branch, against a temporary database. Never use the demo database.

   Check: `./gradlew clean test` passes, and `e2e` accepts the contract.
3. **Frontend and CI (pull request A).** One commit for each point:
   1. Upgrade Angular and TypeScript with `ng update`, and add the `override`.
   2. Upgrade Vitest, jsdom, Playwright, the font and the remaining packages. Raise the budget warning.
   3. Move `frontend/Dockerfile` and `ci.yml` to Node 26.
   4. Move the three workflows to `ubuntu-26.04`. Keep the four job names.
   5. Add a step to the `frontend` job that runs `npm audit --omit=dev --audit-level=high` and can fail. Keep the full report in the job summary.

   Check: the four jobs pass, and the screenshots at 390 and 1280 px, in light and dark, show no unintended change.
4. **Infrastructure and monitoring (pull request C).** Upgrade nginx, Kafka, Prometheus, Alertmanager, blackbox and Grafana. Check:
   - `e2e` and `config` pass.
   - Prometheus and Grafana, started as temporary containers with other names and no published ports, become healthy. Grafana loads the data source and the seven panels. Remove the containers afterwards.
5. **PostgreSQL 19, routine and release notes (pull request C).** One commit for each point:
   1. Change the image, the volume and `AbstractPostgresIntegrationTest`.
   2. Write `docs/maintenance.md` with the [monthly review](#monthly-review), and link it from `docs/README.md`.
   3. Update the docs listed in Scope. `docs/getting-started.md` explains how to move a local database to version 19, or start from an empty one.
   4. Add the `## v1.3.1` section to `CHANGELOG.md`.

   Check: the four jobs pass.
6. *(owner)* **Cut over the published demo**, following [Cutover](#cutover).
7. *(owner)* **Turn on Dependabot alerts** with `gh api -X PUT repos/JuanMaVelezPa/branch-hub/vulnerability-alerts`. Leave automated security fixes off.
8. *(owner)* **Publish `v1.3.1`.** Tag the deployed commit and push the tag. Check: the release appears with its notes.

### Cutover

The demo is down from point 3 to point 7.

1. Update the checkout to the merged `main`. Build the images with `docker compose build`, and download the others with `docker compose pull --ignore-buildable`.
2. Check that `outbox_event` has no event waiting to be published. Write down the row counts of `iam_user`, `iam_audit_log`, `branch` and `flyway_schema_history`.
3. Stop `web` and `app`, so nothing writes to the database.
4. Dump the database with `docker exec branch-hub-postgres pg_dump -Fc`. Save the file outside the repository, readable only by the owner: it holds emails and password hashes. Check that `pg_restore --list` reads it.
5. Run `docker compose down`, **without `-v`**.
6. Start only `postgres`, and restore with `pg_restore --exit-on-error`. This goes before the API starts, or Flyway creates the schema first. Compare the row counts, then run `ANALYZE`.
7. Run `docker compose up -d --wait`.
8. Check both public hostnames, the demo login, a branch creation that reaches the Kafka consumer, the Prometheus targets and the Grafana panels.

**Rollback:** run `docker compose down` without `-v`, check out `v1.3.0`, and run `docker compose up -d --build --wait`. That version uses the old volume, which nobody has changed. Anything written after the cutover is lost.

**Cleanup:** seven days after a good cutover, the owner deletes the dump and the `branch-hub_postgres-data` volume.

### Monthly review

`docs/maintenance.md` lists, with commands:

1. Open Dependabot alerts.
2. `npm outdated` and `npm audit`.
3. New versions of Spring Boot, springdoc, `jjwt`, `logstash-logback-encoder` and Gradle.
4. New tags of every image in `docker-compose.yml` and both Dockerfiles.
5. New major versions of the GitHub Actions.
6. Support end dates of Spring Boot, Angular, Node, PostgreSQL, Prometheus and Grafana.
7. Whether each workaround is still needed: the `openapi-typescript` override and the Flyway warning.

It also states the rule: patches and minors go in one monthly pull request, and a major gets its own.

## Acceptance criteria

- [x] Every version in [Target versions](#target-versions) is in the files the table names, or a newer patch of it.
- [x] `./gradlew clean test` passes on PostgreSQL 19, with at least the 101 current tests.
- [x] No file in `backend/src` imports `com.fasterxml.jackson.databind` or `com.fasterxml.jackson.datatype`.
- [x] A `401` and a `403` from the API have an ISO-8601 `timestamp`, and a test checks it.
- [x] `npm ci` works without `--force` or `--legacy-peer-deps`.
- [x] `npm run build` prints no budget warning, and at least the 62 current unit tests pass.
- [x] `npm audit --omit=dev` reports 0 vulnerabilities.
- [x] A high or critical production vulnerability makes the `frontend` job fail. Lower ones only appear in the summary.
- [x] `backend`, `frontend`, `config` and `e2e` pass on `ubuntu-26.04`, and `e2e` runs both Playwright suites.
- [x] After the restore, the four row counts match the ones taken before the dump.
- [x] On the published demo, `SELECT version()` answers PostgreSQL 19, and all eight containers are healthy.
- [x] The demo account logs in on `code-branchhub.jotaeme.dev` and creates a branch, and the consumer processes its event.
- [x] Every Prometheus target is up, and the Grafana panels show data to an anonymous visitor.
- [x] `docs/maintenance.md` exists and `docs/README.md` links to it.
- [x] Dependabot alerts are on, and Dependabot opens no pull request.
- [x] The tag `v1.3.1` has a GitHub Release whose notes equal its section of `CHANGELOG.md`.

## Decisions taken and discarded

**Chosen by the owner:**

- **The whole stack in one spec, with three pull requests**, over splitting it or doing only the urgent part.
- **Three pull requests**, over one for each of steps 1 to 5. It is less manual work. Pull request C mixes two areas, so a failure there is harder to isolate; the separate commits limit that.
- **PostgreSQL 19 now**, over staying on 18.7, which was the recommendation. Version 18 has support until November 2030, so this is not urgent.
- **Dump and restore**, over an empty volume. It keeps the users, the audit log and the branches.
- **Node 26 LTS**, over Node 24. It has support until April 2029, a year longer. The owner's machine runs Node 24 and moves to 26 too.
- **One cutover at the end**, over deploying after each pull request. It is less manual work, but a failure is harder to isolate.
- **A manual monthly review**, over grouped Dependabot pull requests or Renovate.
- **A checklist plus Dependabot alerts**, over a scheduled issue. The alerts cover the time between reviews.
- **Prometheus 3.13 LTS**, over 3.17, the newest. Version 3.13 has support until 2027-07-31. A normal minor has about six weeks, and 3.17 would end on 2027-01-22.
- **Audit blocks on high and critical production vulnerabilities**, over blocking on any. Fewer pull requests stop because of a finding they did not cause.
- **`v1.3.1`**, over `v1.4.0`. No feature changes, and the roadmap reserves v1.4 for IAM3.

**Chosen while writing, to confirm on review:**

- **Migrate to Jackson 3**, over adding Jackson 2 as an explicit dependency. Boot already uses Jackson 3 for the REST API, and only five files change.
- **Use Boot's `JsonMapper`**, over a bean of our own. All JSON then follows the same rules.
- **Straight to Spring Boot 4.2**, over stopping at 4.1. The trial passed, and 4.1 loses support five months earlier.
- **A new volume name**, over reusing the old one. PostgreSQL 19 does not start on the old volume, and keeping it makes rollback simple.
- **`pg_dump` and `pg_restore`**, over `pg_upgrade`. The database is 8 MB, and `pg_upgrade` needs both versions in one image.
- **An `override` for `openapi-typescript`**, over `--legacy-peer-deps`. It relaxes one package, not all of them.
- **Budget warning at 650 kB**, over trimming 10 kB. The growth comes from the upgrades, and the compressed size is about 158 kB.
- **Lose the Kafka and Prometheus data in the cutover.** Point 2 checks that no event is waiting, and the metrics history of a demo has little value.
- **Release after the cutover**, over before. The tag then names a version that ran in production.

## Identified risks

| Risk | Mitigation |
| --- | --- |
| Flyway 12.11 is not verified with PostgreSQL 19 | The 101 tests pass on it, and the schema has one simple baseline. The monthly review checks for a Flyway version that supports it. |
| PostgreSQL 19.0 is a first release, from November 2026 | The old volume and the dump stay for seven days. The monthly review picks up 19.1. |
| Someone runs `docker compose up` on the server before the cutover | The demo would start with an empty database. The plan forbids it, and the old volume is not touched. |
| All the changes reach the demo at once, and one fails | Each pull request passed CI alone, and the rollback returns to `v1.3.0` with its data. |
| The API starts before the restore, and Flyway creates the tables | Cutover point 6 starts only `postgres`. `--exit-on-error` stops the restore if a table exists. |
| `openapi-typescript` fails with TypeScript 6 | The contract check in `e2e` runs it on every pull request. |
| Grafana 13 changes how an old dashboard looks | Step 4 checks the seven panels before merging. |
| Dependabot alerts may miss Gradle dependencies, because GitHub does not read their resolved versions from `build.gradle` | The monthly review checks them by hand. |
| A new advisory blocks an unrelated pull request | Fix it in its own pull request first. The admin bypass covers an emergency. |
| Spring Boot 4.0 loses support before the cutover | Accepted by the owner: the demo runs 4.0.5 until step 6. |

## What is **not** in this spec

- Image publishing and automatic deployment (SPEC 08).
- Automatic dependency pull requests.
- Java and TypeScript 7 upgrades.
- New features of the upgraded tools.
- Named volumes for Kafka and Prometheus.

Each one of those, if it lands, goes in its own spec.
