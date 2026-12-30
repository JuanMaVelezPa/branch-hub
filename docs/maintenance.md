# Maintenance

A review once a month keeps the stack on supported versions. Nothing updates by itself: Dependabot only sends **alerts** about known vulnerabilities, and opens no pull requests.

**The rule:** patches and minors go together in one monthly pull request. A major gets its own.

## Monthly review

Run the commands from the repository root, unless a step says otherwise. They need `gh`, `curl` and `jq`.

### 1. Open Dependabot alerts

```bash
gh api "repos/{owner}/{repo}/dependabot/alerts?state=open" \
  -q '.[] | [.security_advisory.severity, .dependency.package.name, .html_url] | @tsv'
```

An alert between reviews does not wait for the next one if it is high or critical and affects production.

The alerts can miss Gradle dependencies, because GitHub does not read their resolved versions from `build.gradle`. Step 3 covers them by hand.

### 2. npm packages

From `frontend/`:

```bash
npm outdated    # "Wanted" fits the current range, "Latest" can be a new major
npm audit       # every severity, development packages included
```

`npm update` installs the "Wanted" versions. For a new Angular major, use `npx ng update @angular/core@<major> @angular/cli@<major>`, and check the TypeScript range it supports first.

CI blocks a pull request on high and critical vulnerabilities in production packages. If a new advisory blocks unrelated work, fix it first in its own pull request.

### 3. Backend dependencies and Gradle

Compare the latest releases with `backend/build.gradle` and `backend/gradle/wrapper/gradle-wrapper.properties`:

```bash
for a in org/springframework/boot/spring-boot \
         org/springdoc/springdoc-openapi-starter-webmvc-ui \
         io/jsonwebtoken/jjwt-api \
         net/logstash/logback/logstash-logback-encoder; do
  echo "$a $(curl -s "https://repo1.maven.org/maven2/$a/maven-metadata.xml" | sed -n 's/.*<release>\(.*\)<.*/\1/p')"
done
curl -s https://services.gradle.org/versions/current | jq -r '"gradle \(.version)"'
```

- Spring Boot sets the version of most other libraries, so upgrading it upgrades them too. Check that the springdoc version supports it.
- To upgrade Gradle, run `./gradlew wrapper --gradle-version <version>` twice from `backend/`, and change the `gradle:` image in `backend/Dockerfile`.

### 4. Container images

List what the repository uses, then look for newer tags on Docker Hub:

```bash
docker compose --env-file .env.example -f docker-compose.yml config --images
sed -n 's/^FROM \([^ ]*\).*/\1/p' backend/Dockerfile frontend/Dockerfile
```

- Tags such as `nginx:1.30-alpine` already follow the patches: `docker compose build --pull` downloads the newest one.
- `postgres` is also in `AbstractPostgresIntegrationTest`. Keep both the same. A new **major** needs a dump and a restore into a new volume, as in [getting started](getting-started.md#database-urls).

### 5. GitHub Actions

The workflows use major tags, so only a new major needs a change:

```bash
grep -rhoE 'uses: [^ ]+' .github/workflows | sort -u
for a in actions/checkout actions/setup-java actions/setup-node actions/upload-artifact gradle/actions; do
  echo "$a $(gh api "repos/$a/releases/latest" -q .tag_name)"
done
```

Check `github/codeql-action` on its [releases page](https://github.com/github/codeql-action/releases), because its latest release is a CodeQL bundle, not an action version. Check also whether Playwright supports a newer Ubuntu runner.

### 6. Support end dates

```bash
for p in spring-boot angular nodejs postgresql prometheus grafana; do
  curl -s "https://endoflife.date/api/v1/products/$p/" \
    | jq -r --arg p "$p" '.result.releases[:3][] | "\($p) \(.name) latest=\(.latest.name) eol=\(.eolFrom)"'
done
```

Plan the upgrade before the date, not after. State on 2026-12-29:

| Piece | Version | Supported until |
| --- | --- | --- |
| Spring Boot | 4.2 | 2027-12-31 |
| Angular | 22 | 2028-06-30 |
| Node | 26 | 2029-04-30 |
| PostgreSQL | 19 | 2031-11-19 |
| Prometheus | 3.13 (LTS) | 2027-07-31 |
| Grafana | 13.4 | 2028-03-08 |

Prometheus supports a normal minor for about six weeks, and an LTS for a year. Stay on the LTS: in the review, take its patches, and move to the next LTS when it comes out. The command below shows which versions are LTS:

```bash
curl -s https://endoflife.date/api/v1/products/prometheus/ \
  | jq -r '.result.releases[] | select(.isLts) | "\(.name) latest=\(.latest.name) eol=\(.eolFrom)"' | head -n 3
```

### 7. Workarounds

| Workaround | Remove it when | How to check |
| --- | --- | --- |
| `overrides` for `openapi-typescript` in `frontend/package.json` | The package accepts the TypeScript version we use | `npm view openapi-typescript version peerDependencies` |
| Flyway warns that PostgreSQL 19 is newer than the version it was verified with | A Flyway version that Spring Boot brings supports PostgreSQL 19 | `docker compose logs app \| grep "newer than"` prints nothing |

## After the review

1. Open the pull request. The four required checks must pass.
2. [Deploy it](getting-started.md#deploy-a-new-version) to the published demo, and check both public hostnames.
3. Update the table of support end dates above, and [CHANGELOG.md](../CHANGELOG.md).
