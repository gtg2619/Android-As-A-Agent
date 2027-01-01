#!/system/bin/sh
# Android-As-A-Agent Magisk service.d launcher (minimal footprint, no /system modification)
BASE="/data/adb/android_agent"
WATCHDOG="$BASE/watchdog.sh"
LOG="$BASE/logs/service_d.log"

mkdir -p "$BASE/logs"
{
  echo "[$(date '+%F %T')] service.d triggered"
  # Wait for Android boot completion
  i=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 60 ]; do
    sleep 2
    i=$((i + 1))
  done
  sleep 3
  if [ -x "$WATCHDOG" ]; then
    nohup /system/bin/sh "$WATCHDOG" >> "$BASE/logs/watchdog.log" 2>&1 &
    echo "[$(date '+%F %T')] watchdog launched pid=$!"
  else
    echo "[$(date '+%F %T')] watchdog missing or not executable: $WATCHDOG"
  fi
} >> "$LOG" 2>&1 &
