#!/usr/bin/env bash
set -euo pipefail

image=$1
work=$2
owner="$(id -u):$(id -g)"
audit="$work/audit"
mount=(--user "$owner" -v "$work:/work" -w /work)
readiness=/actuator/health/readiness

fail() {
  echo "$*" >&2
  exit 1
}

check_permissions() {
  local path=$1 mode=$2 actual
  actual=$(stat -c '%a %u:%g' "$path")
  [[ $actual == "$mode $owner" ]] ||
    fail "${path##*/}: expected mode $mode and owner $owner, got $actual"
}

# JSON init keeps generated credentials out of the workflow log. The default
# provider is loopback-only; an allowed dry run writes audit evidence without dispatch.
[[ $owner != 0:* ]] || fail 'This check must run as a non-root user'
mkdir -p "$(dirname "$work")"
mkdir -m 700 "$work"
docker run --rm "${mount[@]}" "$image" init --json >/dev/null
test -s "$work/fennas.yaml"
test -s "$work/fennas.env"
test -s "$work/fennas-tenant.key"
sed -i '/^    dataClass: internal$/a\    showCosts: true' "$work/fennas.yaml"

check_image() (
  mode=$1
  segment=$2
  shift 2
  container=$(docker run -d --read-only --tmpfs /tmp "${mount[@]}" \
    -e FENNAS_CONFIG=/work/fennas.yaml --env-file "$work/fennas.env" \
    -p 127.0.0.1::9090 -p 127.0.0.1::8080 "$@" "$image")
  trap 'docker rm -f "$container" >/dev/null' EXIT
  health="http://$(docker port "$container" 9090/tcp)$readiness"
  gateway="http://$(docker port "$container" 8080/tcp)"
  for ((attempt = 0; attempt < 60; attempt++)); do
    if curl -fs --max-time 2 "$health" | grep -q '"status":"UP"'; then break; fi
    sleep 2
  done
  curl -fs --max-time 2 "$health" | grep -q '"status":"UP"' ||
    fail "$mode: container did not reach readiness"

  logs=$(docker logs "$container" 2>&1)
  if grep -Fq 'restricted method' <<<"$logs"; then
    fail "$mode: startup logged a restricted native method warning"
  fi
  if [[ $mode == default ]]; then
    grep -Fq 'Native attachment OCR beta is disabled' <<<"$logs" ||
      fail "$mode: no native OCR disabled message"
    if grep -Fq 'Reading attachments on' <<<"$logs"; then
      fail "$mode: native OCR started without opt-in"
    fi
  else
    grep -Fq 'Reading attachments on' <<<"$logs" ||
      fail "$mode: no native OCR warmup message"
  fi

  check_permissions "$audit" 700
  test -f "$audit/.lock"
  check_permissions "$audit/.lock" 600
  printf 'Authorization: Bearer %s\n' "$(cat "$work/fennas-tenant.key")" |
    curl -fs --max-time 10 -H @- -H 'Content-Type: application/json' \
      -H 'X-Fennas-Dry-Run: true' \
      --data '{"model":"qwen3","messages":[{"role":"user","content":"CI estimate"}]}' \
      "$gateway/v1/chat/completions" >/dev/null ||
    fail "$mode: local dry run did not succeed"
  test -s "$segment"
  check_permissions "$segment" 600
  docker stop --time 30 "$container" >/dev/null
  echo "$mode: read-only startup and owner-only audit volume permissions passed"
)

first="$audit/fennas-audit-00000001.jsonl"
check_image default "$first"

# Simulate a volume restored with permissive modes. Opening it must protect
# existing segments as well as the lock and the next segment it creates.
chmod 755 "$audit"
chmod 644 "$audit/.lock" "$first"
check_image beta "$audit/fennas-audit-00000002.jsonl" -e FENNAS_ATTACHMENTS_ENABLED=true
check_permissions "$first" 600
