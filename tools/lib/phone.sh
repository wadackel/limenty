# shellcheck shell=bash
# Sourced by tools/dev after tools/lib/adb.sh: getting the phone back onto adb when it has dropped
# off, so nobody has to work out its address and port by hand.
#
# Nothing about a particular phone or network is written here. What is tried comes from three
# places: what the phone advertises over mDNS right now, what it was reached at before (recorded
# from the phone itself while it was attached), and a port someone reads off its screen.

PHONE_CACHE="${LIMENTY_PHONE_CACHE:-${XDG_CACHE_HOME:-$HOME/.cache}/limenty}"
PHONE_HOSTS="$PHONE_CACHE/phone-hosts"         # addresses the phone had, newest first
PHONE_ENDPOINTS="$PHONE_CACHE/phone-endpoints" # host:port adb last reached it at, newest first
# The plain TCP listener `tools/dev wifi` arms. Fixed, unlike the port Android's own wireless
# debugging picks each time it is switched on.
PHONE_TCPIP_PORT=5555

phone_attached() { "$ADB" devices | awk '$2 == "device" && $1 !~ /^emulator-/ { print $1; exit }'; }
phone_state() { "$ADB" devices | awk -v s="$1" '$1 == s { print $2 }'; }

# macOS has no timeout(1), and a connect to an address that drops packets waits far longer than a
# reachable phone ever takes to answer.
with_deadline() {
  local secs=$1 pid watcher rc
  shift
  "$@" &
  pid=$!
  # Off the caller's stdout: a sleeping watcher would otherwise hold a pipe open to the end.
  (sleep "$secs"; kill "$pid" 2>/dev/null) >/dev/null 2>&1 &
  watcher=$!
  wait "$pid" 2>/dev/null && rc=0 || rc=$?
  kill "$watcher" 2>/dev/null || true
  wait "$watcher" 2>/dev/null || true
  return "$rc"
}

phone_prepend() {
  local file=$1 line=$2
  mkdir -p "$PHONE_CACHE"
  { echo "$line"; grep -vxF "$line" "$file" 2>/dev/null || true; } | head -8 > "$file.tmp"
  mv "$file.tmp" "$file"
}

# Called with the phone attached. Its addresses are read off the device, so whichever network it
# is on next time (Wi-Fi, a VPN, a tailnet), an address it had is among the candidates.
phone_remember() {
  local serial=$1 addr
  case "$serial" in *:*) phone_prepend "$PHONE_ENDPOINTS" "$serial" ;; esac
  # Addresses change rarely; reading them costs a round trip on every command otherwise.
  if [ -n "$(find "$PHONE_HOSTS" -mmin -60 2>/dev/null)" ]; then return 0; fi
  for addr in $("$ADB" -s "$serial" shell ip -o -f inet addr 2>/dev/null \
                | awk '$2 != "lo" { split($4, a, "/"); print a[1] }' | tr -d '\r'); do
    phone_prepend "$PHONE_HOSTS" "$addr"
  done
}

# host:port of every wireless-debugging service in sight. adb's mDNS sees it only while the phone
# and this machine share a network.
phone_mdns_endpoints() {
  with_deadline 8 "$ADB" mdns services 2>/dev/null | awk '$2 ~ /_adb-tls-connect/ { print $3 }' || true
}

# Prints the serial once the phone is attached; returns 1 having tried everything. $1, optional,
# is a port or host:port read off the phone's screen.
phone_find() {
  local given=${1:-} mdns ports hosts candidates c serial state
  # The private server has mDNS off so as not to see the phone; reaching it there defeats that.
  if [ -n "${LIMENTY_ADB_PORT:-}" ]; then
    echo "tools/dev: LIMENTY_ADB_PORT is set, and the phone is kept off that private adb server." >&2
    return 1
  fi

  mdns=$(phone_mdns_endpoints)
  # An mDNS-advertised phone this machine has paired with reattaches on its own within a few
  # seconds of the server (re)starting; connecting by hand in that window only races it.
  if [ -n "$mdns" ]; then
    for _ in 1 2 3 4 5; do
      serial=$(phone_attached) && [ -n "$serial" ] && { echo "$serial"; return 0; }
      sleep 1
    done
  fi

  ports=$( { case "$given" in *:*) echo "${given##*:}" ;; ?*) echo "$given" ;; esac
             echo "$mdns" | sed -n 's/.*:\([0-9]*\)$/\1/p'
             sed -n 's/.*:\([0-9]*\)$/\1/p' "$PHONE_ENDPOINTS" 2>/dev/null
             echo "$PHONE_TCPIP_PORT"; } | awk 'NF && !seen[$0]++')
  hosts=$( { case "$given" in *:*) echo "${given%:*}" ;; esac
             echo "$mdns" | sed -n 's/:[0-9]*$//p'
             cat "$PHONE_HOSTS" 2>/dev/null
             sed -n 's/:[0-9]*$//p' "$PHONE_ENDPOINTS" 2>/dev/null; } | awk 'NF && !seen[$0]++')
  # What was read off the screen first, then exact endpoints, then every known address on every
  # known port, port by port: a port mDNS reports on one network is often reachable on the phone's
  # address on another, and an address that drops packets costs a deadline per port tried on it.
  candidates=$( { case "$given" in *:*) echo "$given" ;; esac
                  case "$given" in *:*|"") ;; *) for h in $hosts; do echo "$h:$given"; done ;; esac
                  echo "$mdns"
                  cat "$PHONE_ENDPOINTS" 2>/dev/null
                  for p in $ports; do for h in $hosts; do echo "$h:$p"; done; done; } | awk 'NF && !seen[$0]++')

  if [ -z "$candidates" ]; then
    echo "tools/dev: nothing to try: no wireless-debugging service in sight and no address remembered." >&2
    case "$given" in *:*|"") ;; *) echo "  give the address too: tools/dev connect <address>:$given" >&2 ;; esac
    return 1
  fi
  for c in $candidates; do
    with_deadline 3 "$ADB" connect "$c" >/dev/null 2>&1 || true
    state=$(phone_state "$c")
    case "$state" in
      device) echo "tools/dev: reached the phone at $c" >&2; echo "$c"; return 0 ;;
      unauthorized) echo "tools/dev: $c answered, but the phone is asking whether to allow this computer; accept it there." >&2
                    return 1 ;;
    esac
    # A refused connect can leave an `offline` entry behind, which stalls the next adb_settle.
    [ -z "$state" ] || "$ADB" disconnect "$c" >/dev/null 2>&1 || true
    serial=$(phone_attached) && [ -n "$serial" ] && { echo "$serial"; return 0; }
  done
  echo "tools/dev: tried $(echo "$candidates" | wc -l | tr -d ' ') address(es), none answered:" >&2
  echo "$candidates" | sed 's/^/  /' >&2
  return 1
}

# What to ask the owner for when phone_find came back empty: one thing they do on the phone.
phone_help() {
  cat >&2 <<'EOF'
The phone is not on adb. On the phone, then here:
  - Developer options > Wireless debugging on. Read "IP address & Port" on that screen:
      tools/dev connect <port>          (or <address>:<port>)
  - Never paired with this computer? "Pair device with pairing code" on that screen:
      tools/dev pair <address>:<port> <code>
  - Or plug the cable in once:
      tools/dev wifi
EOF
}
