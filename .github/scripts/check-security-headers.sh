#!/usr/bin/env bash
# Checks that nginx sends its four security headers on every kind of answer, and keeps the
# Cache-Control of each one. Usage: check-security-headers.sh [base-url]
set -euo pipefail

base_url="${1:-http://localhost:18090}"
failed=0

# check <label> <headers> <pattern>...
check() {
  local label="$1" headers="$2" pattern
  shift 2
  for pattern in "$@" \
    "^content-security-policy: default-src 'self'; script-src 'self';" \
    '^x-content-type-options: nosniff' \
    '^referrer-policy: strict-origin-when-cross-origin' \
    '^permissions-policy: camera=\(\)'; do
    if ! grep -qiE "$pattern" <<<"$headers"; then
      echo "::error::$label has no header that matches: $pattern"
      failed=1
    fi
  done
  echo "Checked $label: $(head -n 1 <<<"$headers" | tr -d '\r')"
}

headers_of() {
  curl -sS -o /dev/null -D - "$@"
}

script="$(curl -sS "$base_url/" | grep -oE 'src="/?main-[^"]+\.js"' | head -n 1 | cut -d '"' -f 2)"
: "${script:?index.html has no main script}"

check '/' "$(headers_of "$base_url/")" '^HTTP/[0-9.]+ 200' '^cache-control: no-cache, no-store, must-revalidate'
check '/login' "$(headers_of "$base_url/login")" '^HTTP/[0-9.]+ 200' '^cache-control: no-cache, no-store, must-revalidate'
check 'a .js file' "$(headers_of "$base_url/${script#/}")" '^HTTP/[0-9.]+ 200' '^cache-control: .*immutable'
# 200 or 404, depending on whether the demo is on
check '/api/' "$(headers_of "$base_url/api/v1/public/demo")" '^HTTP/[0-9.]+ (200|404)'

# An address of its own (reserved for documentation), so this does not depend on other checks
for _ in {1..8}; do
  limited="$(headers_of -X POST -H 'CF-Connecting-IP: 203.0.113.30' "$base_url/api/v1/auth/login")"
done
check 'a 429' "$limited" '^HTTP/[0-9.]+ 429' '^retry-after: 10'

exit "$failed"
