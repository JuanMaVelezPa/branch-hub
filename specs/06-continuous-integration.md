# SPEC 06 — Continuous integration with GitHub Actions

> **Status:** Implemented
> **Depends on:** SPEC 02, SPEC 04
> **Related:** SPEC 07 (stack version upgrades, planned), SPEC 08 (continuous deployment, planned)
> **Date:** 2026-12-29
> **Objective:** Check every pull request and every push to `main` with GitHub Actions, protect `main` with those checks, and publish a GitHub Release from the changelog when a version tag is pushed.

## Why this spec exists

SPEC 01 and SPEC 02 left CI as the next step. Today every check runs by hand on the owner's machine, and nothing stops a broken change from reaching `main`.

State on 2026-12-29:

- The repository is public and has no `.github/` folder. `main` has no protection rule.
- The only tag is `v1.1.0`, and there are no GitHub Releases. The changelog lists SPEC 01 to 05 under `Unreleased`, while the roadmap marks v1.2 and v1.3 as done.
- `openapi.generated.ts` matches the running API, `promtool` and `amtool` accept the committed monitoring files, and both Compose configurations are valid in a clean clone. The new checks for these start green.
- `npm audit` reports 56 vulnerabilities, 6 of them in production dependencies.

The original request covered CI, version upgrades and automatic deployment. It was split into three specs, in this order:

1. **SPEC 06, CI** (this one). It gives the upgrades a safety net.
2. **SPEC 07, version upgrades.** Spring Boot 4.0 support ends on 2026-12-31, so it should follow this spec without delay.
3. **SPEC 08, continuous deployment.** GitHub publishes images to GHCR and the server pulls them.

## Scope

**In:**

- **`CI` workflow** (`.github/workflows/ci.yml`), on every pull request, and on every push to `main`. Four jobs, all on `ubuntu-24.04`:
  - `backend`: `./gradlew clean test --rerun` on Java 25 (Temurin). `--rerun` runs the tests even when the Gradle build cache holds a result. Testcontainers uses the runner's Docker.
  - `frontend`: `npm ci`, `npm run build` and `npm test` on Node 22, the version the frontend `Dockerfile` uses. It also runs `npm audit --omit=dev` as a report that never fails the job.
  - `config`: `docker compose config` for the dev and prod setups, `promtool check config` and `amtool check-config`.
  - `e2e`: builds and starts `postgres`, `kafka`, `app` and `web` with Compose, checks the OpenAPI contract, then runs both Playwright smoke suites.
- **OpenAPI contract check**, inside `e2e`: regenerate `openapi.generated.ts` from the running API and fail if the file differs from the committed one.
- **`CodeQL` workflow** (`.github/workflows/codeql.yml`) for `java-kotlin` and `javascript-typescript`, on pull requests, pushes to `main` and once a week.
- **`Release` workflow** (`.github/workflows/release.yml`): a pushed `vX.Y.Z` tag creates a GitHub Release with that version's changelog section.
- **First release, `v1.3.0`:** the current `Unreleased` content plus this spec becomes the `## v1.3.0` section.
- **Protection of `main`** through a repository ruleset.
- **Badges** in `README.md`: CI, CodeQL and latest release.
- **Docs:** `README.md`, `backend/README.md`, `frontend/README.md`, `docs/getting-started.md`, `docs/security.md`, `docs/roadmap/status.md`, `docs/roadmap/evolution.md`, `CLAUDE.md` and `CHANGELOG.md`.

**Out of scope (for future specs):**

- Any version upgrade or vulnerability fix (SPEC 07).
- Publishing images or deploying to the server (SPEC 08).
- Making `npm audit` block a pull request. SPEC 07 does it once the report is clean.
- Dependabot or Renovate. SPEC 07 decides it.
- Coverage reports and thresholds.
- Prettier or lint checks. 57 frontend files do not pass Prettier today, so this needs its own formatting commit first.
- The opt-in `AlertmanagerDiscordIntegrationTest` and the screenshot suite.
- Changes to the `PersonalBranding` repository. The owner makes them there, after this spec closes.

## Data model

This feature introduces no application data, no migration and no API contract change. It adds the following CI configuration.

### Files

| Path | Change |
| --- | --- |
| `.github/workflows/ci.yml` | New. Jobs `backend`, `frontend`, `config`, `e2e`. |
| `.github/workflows/codeql.yml` | New. Job `analyze`, one matrix entry per language. |
| `.github/workflows/release.yml` | New. Job `release`. |
| `.github/scripts/changelog-section.sh` | New. Prints the changelog section of a version, and fails if it is missing or empty. |
| `CHANGELOG.md` | `## Unreleased` content moves under `## v1.3.0`. An empty `## Unreleased` stays on top. |
| `README.md` and the docs listed in Scope | Badges, what CI runs, how to cut a release. |

### Workflow conventions

```yaml
# ci.yml, target shape
name: CI
on:
  pull_request:
  push:
    branches: [main]
permissions:
  contents: read
concurrency:
  group: ci-${{ github.ref }}
  cancel-in-progress: ${{ github.event_name == 'pull_request' }}
```

- These settings match `event-bank/.github/workflows/ci.yml`, the owner's other pipeline.
- Every job of the three workflows runs on `ubuntu-24.04`, never on `ubuntu-latest`. This is the one difference with `event-bank`.
- No path filters. A required check that is skipped by a path filter leaves the pull request waiting forever.
- Every job sets `timeout-minutes`: 15 for `backend`, `frontend`, `config` and `release`, and 30 for `e2e` and `analyze`.
- Actions are pinned to their major version. On 2026-12-29 those are `actions/checkout@v7`, `actions/setup-java@v6`, `actions/setup-node@v7`, `gradle/actions@v6` and `actions/upload-artifact@v7`.
- Only `release` gets `contents: write`, and only `analyze` gets `security-events: write`.
- No workflow uses `pull_request_target`, a repository secret or a self-hosted runner.

### Environment of the `e2e` job

- `.env` is a copy of `.env.example`. Its values are public placeholders that already match the defaults of the Playwright suites.
- The command is `docker compose up -d --build --wait web`. Compose starts `app`, `postgres` and `kafka` as dependencies. The monitoring services, and their Discord files, are not needed.
- The suites use the default `E2E_BASE_URL`, `http://localhost:18090`. The contract check reads `http://localhost:18091/v3/api-docs`.

### Ruleset for `main`

| Setting | Value |
| --- | --- |
| Name and target | `main-protection`, default branch |
| Pull request | Required, 0 approvals |
| Required checks | `backend`, `frontend`, `config`, `e2e` |
| Branch up to date before merging | Not required |
| Force pushes and deletion | Blocked |
| Bypass | Repository admin role |

## Implementation plan

Steps marked *(owner)* are run by the owner. Claude proposes the exact commands. Each step can be committed alone and leaves the project working.

1. **`backend` and `frontend` jobs.** Create `ci.yml` with both jobs, the Gradle and npm caches, and the `npm audit` report written to the job summary. Upload the backend test reports when the job fails. Check: *(owner)* push the branch and open the pull request. Both jobs pass.
2. **`config` job.** Validate dev with `.env.example`. Validate prod with `.env.prod.example` and both Compose files. Run `promtool` and `amtool` from the image tags read from `docker-compose.yml`, so a later upgrade changes them in one place. Check: the job passes.
3. **`e2e` job: stack and smoke suites.** Start the stack, install Chromium with its system packages, and run `test:e2e:smoke` and `test:e2e:admin-smoke`. On failure, print the Compose logs and upload `frontend/test-results/`. Check: the job passes.
4. **`e2e` job: contract check.** Before the smoke suites, run `npm run openapi:generate` and then `git diff --exit-code` on `openapi.generated.ts`. The failure message names the command that fixes it. Check: the job passes, and a temporary commit that edits the generated file makes it fail. Drop that commit afterwards.
5. **CodeQL.** Create `codeql.yml` with the weekly schedule. Pin `github/codeql-action` to its current major version. Check: both languages finish and results appear in the Security tab. Record any finding, and fix it here only if the fix is small.
6. **Release workflow.** Create `changelog-section.sh` and `release.yml`. The job fails if the tagged commit is not on `main`, or if the changelog has no section for the tag. Check locally: the script prints the `v1.1.0` section, and exits with an error for `v9.9.9`.
7. **Badges and docs.** Add the three badges under the `README.md` title and update the docs listed in Scope. In `docs/roadmap/status.md`, record SPEC 06 as done and SPEC 07 as next.
8. **Prepare `v1.3.0`.** Move the `Unreleased` content under `## v1.3.0`, add the SPEC 06 entry, and state that the release closes waves 2 and 3 (v1.2 and v1.3). Update the roadmap line of `README.md` to `v1.0` to `v1.3`.
9. *(owner)* **Merge the pull request** with every check green.
10. *(owner)* **Protect `main`.** Create the ruleset with the `gh api` command Claude proposes. Check: `gh api repos/JuanMaVelezPa/branch-hub/rulesets` lists `main-protection` as active.
11. *(owner)* **Publish `v1.3.0`.** Tag the merge commit and push the tag. Check: the release appears with its notes, and the three badges show their state.

**Rollback:** delete the ruleset, then revert the pull request. The running application does not change in any step.

## Acceptance criteria

- [x] A pull request to `main` runs `backend`, `frontend`, `config` and `e2e`, and all four pass.
- [x] A push to `main` runs the same four jobs.
- [x] The `backend` job runs the Testcontainers integration tests, not only unit tests.
- [x] A pull request with a failing backend or frontend test shows a red check.
- [x] Editing `openapi.generated.ts` by hand makes `e2e` fail with a message that names `npm run openapi:generate`.
- [x] Both Playwright smoke suites run in `e2e` against the stack started in that job, never against `code-branchhub.jotaeme.dev`.
- [x] A failed `e2e` run has the Compose logs in its output and the Playwright results as an artifact.
- [x] The `frontend` job summary shows the `npm audit` report, and the job passes even with vulnerabilities.
- [x] CodeQL reports results for `java-kotlin` and `javascript-typescript` in the Security tab.
- [x] A new push to an open pull request cancels its previous `CI` run.
- [x] A pull request with a red required check cannot be merged without the admin bypass.
- [x] A force push to `main` is rejected for anyone without the bypass. Checked in the ruleset only: the owner has the bypass, so it was not tried with a push.
- [x] Pushing the tag `v1.3.0` creates a GitHub Release whose notes equal the `## v1.3.0` section of `CHANGELOG.md`.
- [x] `changelog-section.sh` exits with an error for a version that has no section.
- [x] `README.md` shows the CI, CodeQL and release badges, and each one links to its page.
- [x] The workflows use no repository secret, no `pull_request_target` and no self-hosted runner.

## Decisions taken and discarded

**Chosen by the owner:**

- **Three specs, CI first**, over upgrading first or joining CI and CD. CI then validates each upgrade, and deployment arrives with a current stack.
- **E2E on a temporary Compose stack in the runner.** It also tests both Dockerfiles. The published demo was never an option, because the suites need a SUPER_ADMIN and create data.
- **Contract check in CI.** The typed contract only protects the SPA if the generated file is current.
- **CodeQL plus an informative `npm audit`**, over no security checks. A blocking audit would keep every pull request red until SPEC 07.
- **Pull request with green checks and no approvals.** The owner works alone, so a required approval would block every merge.
- **Admin bypass allowed**, over a rule with no exceptions. A GitHub Actions outage must not block an urgent fix.
- **Releases from a pushed tag**, over `release-please`. The changelog is written by hand and versions follow roadmap waves, not commit types.
- **Pinned runner `ubuntu-24.04`**, over `ubuntu-latest`. Decided during step 3: `ubuntu-latest` is already Ubuntu 26.04, and Playwright 1.59.1 cannot install Chromium there. A pinned version changes only when the owner decides it.
- **Start at `v1.3.0`**, over `v1.4.0`. The roadmap marks waves 2 and 3 as done and reserves v1.4 for IAM3.

**Chosen while writing, to confirm on review:**

- **The contract check lives in `e2e`**, over a job of its own. It needs the running API, and a second stack would double the slowest part of the pipeline.
- **CodeQL is not a required check.** Its findings are visible on the pull request, but a new query release should not block unrelated work.
- **Node 22 in CI**, to test what the image ships. SPEC 07 changes both together.
- **Major version tags for actions**, over commit hashes. They match `event-bank` and need less upkeep. No secret is exposed, and only official GitHub and Gradle actions are used.
- **No retroactive release for `v1.1.0`.** The workflow only reacts to new tags.

## Identified risks

| Risk | Mitigation |
| --- | --- |
| Flaky `e2e`, because Kafka and the API start slowly on a small runner | `--wait` uses the existing health checks, Playwright already retries once, and the job prints the logs when it fails. |
| Docker Hub rate limits on shared runners | Re-run the job. If it repeats, a later change can add a registry mirror or a login. |
| GitHub retires the `ubuntu-24.04` runner some day | SPEC 07 upgrades Playwright, and then moves every job to `ubuntu-26.04` in one change. |
| Renaming a job leaves a required check that never reports | The job names are listed in this spec and in `CLAUDE.md`. Renaming one means updating the ruleset. |
| CodeQL does not yet support a Java 25 feature used in the code | Step 5 checks it before merging. CodeQL is not required, so it cannot block a merge. |
| Spring Boot 4.0 loses support on 2026-12-31, while this spec is in progress | SPEC 07 starts right after this one, with Spring Boot as its first upgrade after the security patches. |

## What is **not** in this spec

- Version upgrades, vulnerability fixes, Dependabot and a blocking audit (SPEC 07).
- Image publishing and automatic deployment (SPEC 08).
- Coverage, Prettier and lint checks.
- Updates to the `PersonalBranding` repository.

Each one of those, if it lands, goes in its own spec or repository.
