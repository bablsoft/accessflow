#!/usr/bin/env bash
# Start command for the Glama listing: runs PostgreSQL, Redis and AccessFlow, then speaks MCP over
# stdio. Only MCP messages may reach stdout, so everything else goes to the log or stderr.
set -euo pipefail
OPT=/opt/accessflow
. "$OPT/env"

pg_ctlcluster 17 main start >&2
redis-server --bind 127.0.0.1 --save '' --daemonize yes >/dev/null
java -Xmx768m -XX:TieredStopAtLevel=1 -jar "$OPT/app.jar" > /var/log/accessflow.log 2>&1 &
APP=$!

stop() {
    kill "$APP" 2>/dev/null || true
    wait "$APP" 2>/dev/null || true
    redis-cli shutdown nosave >/dev/null 2>&1 || true
    pg_ctlcluster 17 main stop -m fast >&2 || true
}
trap stop EXIT

if ! APP_PID=$APP node "$OPT/bridge.mjs"; then
    tail -n 60 /var/log/accessflow.log >&2
    exit 1
fi
