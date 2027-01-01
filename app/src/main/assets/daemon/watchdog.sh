#!/system/bin/sh
# Android-As-A-Agent Persistent Root Watchdog
# Manages:
#   1) Persistent ADB over TCP (LAN-only via iptables)
#   2) Persistent SSHD on 0.0.0.0 (pubkey-only, Dropbear or OpenSSH)
#   3) Agent MCP port (LAN-only via iptables) + EngineForegroundService keepalive

BASE="/data/adb/android_agent"
CONF="$BASE/config.env"
PIDFILE="$BASE/run/watchdog.pid"
LOG="$BASE/logs/watchdog.log"

mkdir -p "$BASE/run" "$BASE/logs" "$BASE/ssh" "$BASE/bin"

# Prevent duplicate watchdog instances
if [ -f "$PIDFILE" ]; then
  OLD_PID="$(cat "$PIDFILE" 2>/dev/null)"
  if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
    exit 0
  fi
fi
echo $$ > "$PIDFILE"

log() {
  echo "[$(date '+%F %T')] $*"
}

load_config() {
  ADB_ENABLED=1
  ADB_PORT=5555
  SSHD_ENABLED=1
  SSHD_PORT=2222
  AGENT_ENABLED=1
  AGENT_PORT=18765
  APP_PKG="io.androidasaagent.app"
  if [ -f "$CONF" ]; then
    # shellcheck disable=SC1090
    . "$CONF"
  fi
}

apply_lan_firewall() {
  # Enforce LAN-only access on ADB_PORT and AGENT_PORT while keeping SSHD_PORT open on 0.0.0.0
  # Uses a dedicated iptables chain AAA_LAN_GUARD so rules are idempotent and cleanly removable.
  for IPT in /system/bin/iptables /system/bin/ip6tables; do
    [ -x "$IPT" ] || continue
    "$IPT" -N AAA_LAN_GUARD 2>/dev/null || "$IPT" -F AAA_LAN_GUARD
    "$IPT" -D INPUT -j AAA_LAN_GUARD 2>/dev/null || true
    "$IPT" -I INPUT 1 -j AAA_LAN_GUARD

    # Allow loopback always
    "$IPT" -A AAA_LAN_GUARD -i lo -j RETURN

    if [ "$IPT" = "/system/bin/iptables" ]; then
      # For ADB_PORT & AGENT_PORT: allow RFC1918 private LAN & CGNAT/Tailscale (100.64.0.0/10), drop others
      for P in "$ADB_PORT" "$AGENT_PORT"; do
        [ -n "$P" ] || continue
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s 127.0.0.0/8 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s 10.0.0.0/8 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s 172.16.0.0/12 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s 192.168.0.0/16 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s 100.64.0.0/10 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -j DROP
      done
    else
      # IPv6: allow loopback & link-local/ULA LAN, drop global unicast to ADB_PORT & AGENT_PORT
      for P in "$ADB_PORT" "$AGENT_PORT"; do
        [ -n "$P" ] || continue
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s ::1/128 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s fe80::/10 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -s fc00::/7 -j RETURN
        "$IPT" -A AAA_LAN_GUARD -p tcp --dport "$P" -j DROP
      done
    fi
  done
}

ensure_adb() {
  if [ "$ADB_ENABLED" != "1" ]; then
    CUR="$(getprop service.adb.tcp.port)"
    if [ -n "$CUR" ] && [ "$CUR" != "-1" ]; then
      setprop service.adb.tcp.port -1
      stop adbd && start adbd
      log "ADB TCP disabled"
    fi
    return
  fi

  CUR="$(getprop service.adb.tcp.port)"
  LISTENING="$(ss -tln 2>/dev/null | grep ":${ADB_PORT} ")"
  if [ "$CUR" != "$ADB_PORT" ] || [ -z "$LISTENING" ]; then
    setprop service.adb.tcp.port "$ADB_PORT"
    setprop persist.adb.tcp.port "$ADB_PORT"
    stop adbd
    sleep 1
    start adbd
    log "ADB TCP enforced on port $ADB_PORT (LAN-only via iptables)"
  fi
}

ensure_sshd() {
  SSH_PIDFILE="$BASE/run/sshd.pid"
  AUTH_KEYS="$BASE/ssh/authorized_keys"
  mkdir -p "$BASE/ssh"
  chmod 700 "$BASE/ssh"
  touch "$AUTH_KEYS"
  chmod 600 "$AUTH_KEYS"

  if [ "$SSHD_ENABLED" != "1" ]; then
    if [ -f "$SSH_PIDFILE" ]; then
      kill "$(cat "$SSH_PIDFILE" 2>/dev/null)" 2>/dev/null || true
      rm -f "$SSH_PIDFILE"
      log "SSHD stopped by config"
    fi
    return
  fi

  # Check if already alive
  if [ -f "$SSH_PIDFILE" ] && kill -0 "$(cat "$SSH_PIDFILE" 2>/dev/null)" 2>/dev/null; then
    return
  fi

  # Priority 1: Standalone Dropbear in $BASE/bin/dropbear
  if [ -x "$BASE/bin/dropbear" ]; then
    HOST_KEY="$BASE/ssh/dropbear_ed25519_host_key"
    if [ ! -f "$HOST_KEY" ] && [ -x "$BASE/bin/dropbearkey" ]; then
      "$BASE/bin/dropbearkey" -t ed25519 -f "$HOST_KEY" >/dev/null 2>&1
    fi
    # -s: disable password logins, -g: disable root password logins (pubkey only!)
    # -R: auto-generate host keys if needed, -p 0.0.0.0:$SSHD_PORT
    mkdir -p /data/adb/android_agent/home/.ssh
    chmod 700 /data/adb/android_agent/home/.ssh
    cp "$AUTH_KEYS" /data/adb/android_agent/home/.ssh/authorized_keys
    chmod 600 /data/adb/android_agent/home/.ssh/authorized_keys
    HOME="$BASE/home" "$BASE/bin/dropbear" -s -g -R -E \
      -r "$HOST_KEY" \
      -p "0.0.0.0:${SSHD_PORT}" \
      -P "$SSH_PIDFILE" >> "$BASE/logs/sshd.log" 2>&1
    log "Dropbear SSHD started on 0.0.0.0:${SSHD_PORT} (pubkey-only)"
    return
  fi

  # Priority 2: Termux OpenSSH daemon (run as Termux UID or root with Termux libs, pubkey-only)
  TERMUX_USR="/data/data/com.termux/files/usr"
  if [ -x "$TERMUX_USR/bin/sshd" ]; then
    SSHD_CFG="$BASE/ssh/sshd_config"
    HOST_KEY="$BASE/ssh/ssh_host_ed25519_key"
    if [ ! -f "$HOST_KEY" ] && [ -x "$TERMUX_USR/bin/ssh-keygen" ]; then
      LD_LIBRARY_PATH="$TERMUX_USR/lib" "$TERMUX_USR/bin/ssh-keygen" -t ed25519 -f "$HOST_KEY" -N "" >/dev/null 2>&1
    fi
    cat > "$SSHD_CFG" <<EOF
Port ${SSHD_PORT}
ListenAddress 0.0.0.0
HostKey ${HOST_KEY}
PidFile ${SSH_PIDFILE}
PubkeyAuthentication yes
AuthorizedKeysFile ${AUTH_KEYS}
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin prohibit-password
StrictModes no
Subsystem sftp ${TERMUX_USR}/libexec/sftp-server
EOF
    LD_LIBRARY_PATH="$TERMUX_USR/lib" \
      PREFIX="$TERMUX_USR" \
      HOME="/data/data/com.termux/files/home" \
      PATH="$TERMUX_USR/bin:/product/bin:/system/bin:/system/xbin" \
      "$TERMUX_USR/bin/sshd" -f "$SSHD_CFG" -E "$BASE/logs/sshd.log"
    log "Termux OpenSSH started on 0.0.0.0:${SSHD_PORT} (pubkey-only)"
    return
  fi
}

ensure_agent_service() {
  if [ "$AGENT_ENABLED" != "1" ]; then
    return
  fi
  LISTENING="$(ss -tln 2>/dev/null | grep ":${AGENT_PORT} ")"
  if [ -z "$LISTENING" ]; then
    # Whitelist battery & background restrictions
    dumpsys deviceidle whitelist +"$APP_PKG" >/dev/null 2>&1 || true
    appops set "$APP_PKG" RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
    appops set "$APP_PKG" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
    am start-foreground-service -n "${APP_PKG}/${APP_PKG}.server.EngineForegroundService" >/dev/null 2>&1 || true
    log "Triggered EngineForegroundService start (MCP port ${AGENT_PORT})"
  fi
}

log "Watchdog started (pid=$$)"
while true; do
  load_config
  apply_lan_firewall
  ensure_adb
  ensure_sshd
  ensure_agent_service
  sleep 25
done
