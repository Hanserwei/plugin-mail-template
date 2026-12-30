#!/usr/bin/env bash
# Run only on disposable loopback services, never against an existing site.
set -euo pipefail

if [[ $# != 3 ]]; then
    echo "Usage: $0 halo-2.28.1.jar plugin-mail-template-1.1.5.jar plugin-mail-template-VERSION.jar" >&2
    exit 2
fi
printf '%s  %s\n' 93130feea1fffc61f6a1e079ef70739203d33efefbc027e3f96dc0073cad4dc7 "$1" | sha256sum -c -
engine="${CONTAINER_ENGINE:-docker}"
work=$(mktemp -d)
cleanup() {
    if [[ -n ${pid:-} ]]; then
        kill "$pid" 2>/dev/null || true
        wait "$pid" || true
    fi
    if [[ -n ${sink:-} ]]; then
        "$engine" stop "$sink" >/dev/null || true
    fi
    rm -rf -- "$work"
}
trap cleanup EXIT
sink=$("$engine" run --rm -d -p 127.0.0.1::8025 -p 127.0.0.1::1025 \
    -e MP_SMTP_AUTH_ACCEPT_ANY=1 -e MP_SMTP_AUTH_ALLOW_INSECURE=1 docker.io/axllent/mailpit:v1.33.0)
smtp=$("$engine" port "$sink" 1025/tcp)
inbox=$("$engine" port "$sink" 8025/tcp)
java -XX:ActiveProcessorCount=4 -Xmx1g -jar "$1" --server.address=127.0.0.1 --server.port=0 \
    --halo.work-dir="$work" --halo.security.basic-auth.disabled=false \
    --halo.notification.transient-email-cleanup-cron=- >"$work/server.log" 2>&1 &
pid=$!
for _ in {1..120}; do
    port=$(sed -n 's/.*Netty started on port \([0-9]*\).*/\1/p' "$work/server.log")
    if [[ -n "$port" ]]; then break; fi
    kill -0 "$pid" 2>/dev/null || break
    sleep 1
done
if [[ -z "$port" ]]; then
    tail -40 "$work/server.log" >&2
    exit 1
fi
node ui/e2e/halo.mjs "$port" "${smtp##*:}" "${inbox##*:}" "$2" "$3"
cmp "$3" "$work/plugins/$(basename "$3")"
