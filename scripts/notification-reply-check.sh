#!/bin/bash
# `notifications actions` and `notifications reply` on the Wear fixture, as a watch and then as a phone, against the local
# runtime or a Linux image: notification-reply-check.sh APK OUTPUT [IMAGE]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$(mkdir -p "$2" && cd "$2" && pwd)"
port="${WEAR_PORT:-7551}"
cp "$1" "$out/wear.apk"
name=apksim-notify-$$
pid=
trap 'if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then kill "$pid" || true; fi; [[ -z "${3:-}" ]] || docker rm -f "$name" >/dev/null 2>&1 || true' EXIT
drive() { APKSIM_DRIVE_TRIES=900 python3 "$root/scripts/drive.py" "$port" "$@"; }

for device in watch phone; do
  args=(--headless --device "$device" --permissions grant --activity .NotifyActivity --control "$port")
  if [[ -n "${3:-}" ]]; then
    platform="linux/$(docker image inspect -f '{{.Architecture}}' "$3")"
    docker run -d --name "$name" --platform "$platform" -p "127.0.0.1:$port:$port" -v "$out:/work" "$3" \
      "${args[@]}" --control-bind 0.0.0.0 wear.apk >/dev/null
  else
    "${APKSIM:-$root/apksim}" "${args[@]}" "$out/wear.apk" >"$out/$device.log" 2>&1 &
    pid=$!
  fi
  answered=  # Docker's port proxy accepts before the app listens
  for _ in $(seq 1 480); do
    if APKSIM_DRIVE_TRIES=1 python3 "$root/scripts/drive.py" "$port" ping 2>/dev/null | grep -q pong; then answered=1; break; fi
    sleep 0.25
  done
  [[ -n "$answered" ]] || { echo "The $device never answered on the control channel" >&2; exit 1; }
  # Numbered as they were posted: 1 the message, 2 with actions of its own for a watch, 3 whose reply is FLAG_IMMUTABLE.
  drive 'wait until text=Notifications present 15000' 'settle 10000 300' 'notifications actions 1' 'notifications actions 2' \
    'notifications reply 1 See you at eight' 'settle 5000 300' notifications \
    'notifications reply last Later' 'settle 5000 300' notifications \
    'notifications reply 2 x' 'notifications action 2 1' 'settle 5000 300' notifications \
    'notifications reply 3 x' 'settle 5000 300' notifications quit >"$out/$device.txt"
  if [[ -n "${3:-}" ]]; then
    docker logs "$name" >"$out/$device.log" 2>&1 || true
    docker rm -f "$name" >/dev/null
  else
    wait "$pid" || true
    pid=
  fi
  [[ "$device" == watch ]] && action='Run again' || action='Open on phone'
  for want in 'actions 1 -> 1: Reply (takes a text: On my way, Later) ; 2: Mark read' "actions 2 -> 1: $action" \
      'reply 1 (16 characters) -> ok' '1: Ana — typed: See you at eight' 'reply last (5 characters) -> ok' '1: Ana — chosen: Later' \
      'reply 2 (1 characters) -> it takes no reply' "1: Ana — pressed: $action" 'reply 3 (1 characters) -> sent, but' '1: Ana — pressed: Note'; do
    grep -Fq -- "$want" "$out/$device.txt" || { printf 'notification-reply-check, %s: no "%s" in\n%s\n' "$device" "$want" "$(cat "$out/$device.txt")" >&2; exit 1; }
  done
  if grep -E 'control .*(eight|Later)' "$out/$device.log"; then echo "notification-reply-check: the log has a reply's text" >&2; exit 1; fi
done
echo "Replies reached the app, typed and chosen, and a watch had its own actions"
