#!/usr/bin/env bash
# Does through the API what the quickstart has a new user do in the web UI. On a Postfly that
# has just started with deploy/compose.yml, and has no admin yet, it creates the admin, a source
# that checks webhooks as GitHub signs them and a destination, connects the two, sends a signed
# webhook and waits until it is delivered.
#
#   deploy/quickstart-test.sh [the address of Postfly, http://localhost:8080 by itself]
#
# With EXPECTED_VERSION=0.1.0, it also checks that Postfly says it is that version.
#
# The destination is a second source of the same Postfly, which Postfly reaches by the name of
# its Compose service. What arrives there is stored as well, and is compared with what was sent,
# byte for byte. Nothing is removed afterwards, so use an instance that is thrown away. It needs
# curl, jq and openssl.
set -euo pipefail

POSTFLY="${1:-http://localhost:8080}"
# Where Postfly reaches itself: by the name of its service in deploy/compose.yml.
SELF=http://postfly:8080
PATIENCE_SECONDS=60

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cookies="$work/cookies"

fail() {
  echo "The quickstart test failed: $*" >&2
  exit 1
}

# The CSRF token, from the cookie that the last answer set.
token() {
  awk '$6 == "XSRF-TOKEN" { print $7 }' "$cookies"
}

# A request of the API, as the admin who signed in. Prints the answer, and stops the test when
# the answer is an error.
api() {
  local method=$1 path=$2 answer
  local args=(--fail-with-body --silent --show-error --cookie "$cookies" --cookie-jar "$cookies"
    --request "$method" --header "X-XSRF-TOKEN: $(token)")
  if [ $# -gt 2 ]; then
    args+=(--header 'Content-Type: application/json' --data-raw "$3")
  fi
  answer=$(curl "${args[@]}" "$POSTFLY$path") || fail "$method $path was answered with: $answer"
  printf '%s' "$answer"
}

started=$SECONDS

# The cookie with the CSRF token, and whether the instance still has no admin.
session=$(curl --fail --silent --show-error --cookie-jar "$cookies" "$POSTFLY/api/auth/session") \
  || fail "Postfly does not answer at $POSTFLY."
[ "$(jq -r .setupRequired <<<"$session")" = true ] \
  || fail "Postfly has an admin already. Start it with a new database."

password=$(openssl rand -hex 24)
api POST /api/auth/setup "$(jq -n --arg password "$password" \
  '{email: "admin@example.com", password: $password}')" > /dev/null
echo "Created the admin."

if [ -n "${EXPECTED_VERSION:-}" ]; then
  shown=$(api GET /api/instance | jq -r .version)
  [ "$shown" = "$EXPECTED_VERSION" ] \
    || fail "Postfly says that it is version $shown, and not $EXPECTED_VERSION."
  echo "Postfly is version $shown."
fi

secret=$(openssl rand -hex 32)
github=$(api POST /api/sources "$(jq -n --arg secret "$secret" \
  '{name: "GitHub", verifier: "github", secret: $secret}')")
received=$(api POST /api/sources '{"name": "Received", "verifier": "none"}')
destination=$(api POST /api/destinations "$(jq -n \
  --arg url "$SELF/in/$(jq -r .slug <<<"$received")" '{name: "Postfly itself", url: $url}')")
api POST /api/connections "$(jq -n \
  --arg source "$(jq -r .id <<<"$github")" --arg destination "$(jq -r .id <<<"$destination")" \
  '{sourceId: $source, destinationId: $destination}')" > /dev/null
echo "Created a source, a destination, and the connection between them."

# A body that only comes through as it was sent: two spaces, and letters that are not ASCII.
printf '{"zen": "Keep it logically awesome.",  "sender": "Grüße"}\n' > "$work/body"
signature=$(openssl dgst -sha256 -hmac "$secret" < "$work/body" | awk '{ print $NF }')
delivery=$(openssl rand -hex 16)

# Sends the body as GitHub would, with this value of X-Hub-Signature-256. Prints the status.
send() {
  curl --silent --show-error --output "$work/answer" --write-out '%{http_code}' \
    --request POST --header 'Content-Type: application/json' \
    --header 'X-GitHub-Event: ping' --header "X-GitHub-Delivery: $delivery" \
    --header "X-Hub-Signature-256: $1" --data-binary @"$work/body" \
    "$POSTFLY/in/$(jq -r .slug <<<"$github")"
}

[ "$(send "sha256=$(openssl rand -hex 32)")" = 401 ] \
  || fail "A webhook with a wrong signature was not refused: $(cat "$work/answer")"
[ "$(send "sha256=$signature")" = 200 ] \
  || fail "The signed webhook was not taken: $(cat "$work/answer")"
event=$(jq -r .id "$work/answer")
echo "Sent a webhook. Postfly refused it with a wrong signature and took it with the right one."

# The state of the delivery of the webhook, or none while it has none.
state() {
  api GET "/api/events/$event" | jq -r '.deliveries[0].state // "none"'
}

waited=$SECONDS
until [ "$(state)" = SUCCEEDED ]; do
  if [ "$(state)" = FAILED ] || [ $((SECONDS - waited)) -ge $PATIENCE_SECONDS ]; then
    fail "The webhook was not delivered: $(api GET "/api/events/$event" | jq -c .deliveries)"
  fi
  sleep 1
done

arrived=$(api GET "/api/events?source=$(jq -r .id <<<"$received")" | jq -r '.items[0].id // ""')
[ -n "$arrived" ] || fail "The delivery succeeded, and nothing arrived at the destination."
curl --fail --silent --show-error --cookie "$cookies" --output "$work/arrived" \
  "$POSTFLY/api/events/$arrived/body"
cmp -s "$work/body" "$work/arrived" || fail "What arrived at the destination is not what was sent."

echo "Received and delivered a webhook in $((SECONDS - started)) seconds."
