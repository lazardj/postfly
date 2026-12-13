#!/usr/bin/env bash
# Runs the load test from start to end: builds Postfly and starts it with a new database, warms
# it up, sends webhooks with k6, waits until Postfly has delivered them, prints what the
# database knows about the deliveries, and removes everything again. README.md explains the
# settings.
set -euo pipefail
cd "$(dirname "$0")"

export SENDERS="${SENDERS:-50}"
export DURATION="${DURATION:-60s}"
export RATE="${RATE:-0}"
WARMUP="${WARMUP:-15s}"
DELIVER="${DELIVER:-true}"
AT_ONCE="${AT_ONCE:-5}"
DRAIN_SECONDS="${DRAIN_SECONDS:-300}"
KEEP="${KEEP:-false}"

# Postfly does not start without a key. This one goes away with the database.
export POSTFLY_ENCRYPTION_KEY="${POSTFLY_ENCRYPTION_KEY:-$(openssl rand -base64 32)}"

compose() {
  docker compose --file docker-compose.yml "$@"
}

sql() {
  compose exec --no-TTY postgres \
    psql --username postfly --dbname postfly --quiet --tuples-only --no-align "$@"
}

send() {
  compose run --rm --env SENDERS --env RATE --env DURATION="$1" k6 run "${@:2}" \
    /loadtest/ingest.js
}

waiting() {
  sql --command \
    "SELECT count(*) FROM deliveries WHERE state IN ('PENDING', 'RETRYING', 'IN_FLIGHT')"
}

# Returns when Postfly has delivered what it received, or when the time to wait is over.
wait_until_delivered() {
  local since=$SECONDS
  while [ "$(waiting)" != 0 ] && [ $((SECONDS - since)) -lt "$DRAIN_SECONDS" ]; do
    sleep 2
  done
  waited=$((SECONDS - since))
}

remove_everything() {
  if [ "$KEEP" != true ]; then
    compose down --volumes --remove-orphans
  fi
}
trap remove_everything EXIT

compose up --build --detach --wait
sql --set deliver="$DELIVER" --set at_once="$AT_ONCE" < seed.sql

# A Java program is slow in its first seconds. What is sent now is not counted: it is removed
# before the run that is measured.
echo "Warming up for $WARMUP."
send "$WARMUP" --quiet --summary-mode disabled
wait_until_delivered
sql --command "TRUNCATE events CASCADE"

# The report is printed even when k6 says that the run failed.
k6_status=0
send "$DURATION" || k6_status=$?

if [ "$DELIVER" = true ]; then
  echo "Waiting until Postfly has delivered what it received, $DRAIN_SECONDS seconds at most."
  wait_until_delivered
  echo "Waited for $waited seconds after the last webhook."
fi
sql < report.sql

exit "$k6_status"
