#!/usr/bin/env bash
# Checks that nginx limits the logins of one visitor and leaves the others alone.
# Usage: check-login-rate-limit.sh [base-url]
set -euo pipefail

base_url="${1:-http://localhost:18090}"

# Prints "<status> <content type>". The account does not exist, so no real one gets locked.
login() {
  curl -sS -o /dev/null -w '%{http_code} %{content_type}\n' \
    -H "CF-Connecting-IP: $1" \
    -H 'Content-Type: application/json' \
    -d '{"username":"rate-limit-check@example.com","password":"wrong"}' \
    "$base_url/api/v1/auth/login"
}

# 203.0.113.0/24 is reserved for documentation, so no real visitor has these addresses
limited=0
for attempt in {1..8}; do
  answer="$(login 203.0.113.10)"
  echo "Login $attempt: $answer"
  if [[ "$answer" == '429 application/problem+json'* ]]; then
    limited=$((limited + 1))
  fi
done

if ((limited == 0)); then
  echo "::error::None of the 8 logins from one address got a 429 with application/problem+json."
  exit 1
fi

# 422 is the normal answer to wrong credentials. Any other status means that the login did not reach the API
answer="$(login 203.0.113.20)"
echo "Login from another address: $answer"
if [[ "$answer" != 422* ]]; then
  echo "::error::A login from another address must reach the API and get a 422, but it got: $answer"
  exit 1
fi
