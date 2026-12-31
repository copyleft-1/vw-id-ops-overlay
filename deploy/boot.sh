#!/bin/sh
# OpsOverlayAgent injector (one-shot):
#   wait for HMI java -> allow other boot agents to attach -> attach to HMI -> exit
DIR=/data/ops-overlay
LOG=$DIR/boot.log
AGENT=$DIR/ops-overlay-agent.jar
JAVA=/lge/hmi/jvm/bin/java
TOOLS=/lge/hmi/jvm/lib/tools.jar
AGENT_LOG=/tmp/ops-overlay.log
MARK=/tmp/ops-overlay.done

[ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -ge 131072 ] && mv -f "$LOG" "$LOG.1" 2>/dev/null
log() { echo "$(date '+%F %T') $*" >> "$LOG" 2>/dev/null; }

log "=== ops-overlay boot start ==="

i=0
pid=""
while [ "$i" -lt 90 ]; do
  pid=$(ps -eo pid,args 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
  [ -z "$pid" ] && pid=$(ps 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
  [ -n "$pid" ] && break
  sleep 2
  i=$((i + 1))
done
if [ -z "$pid" ]; then
  log "no MIBMain after 180s"
  exit 1
fi
log "hmi pid=$pid"
if [ -f "$MARK" ] && [ "$(cat "$MARK" 2>/dev/null)" = "$pid" ]; then
  log "already installed pid=$pid"
  exit 0
fi

# give other HMI attach agents a head start
sleep 14

tries=0
while [ "$tries" -lt 10 ]; do
  tries=$((tries + 1))
  before=$(wc -c < "$AGENT_LOG" 2>/dev/null || echo 0)
  out=$("$JAVA" -cp "$TOOLS:$DIR/attach-loader.jar" carplay.loader.AttachLoader --pid "$pid" --agent "$AGENT" 2>&1)
  rc=$?
  log "try=$tries attach_rc=$rc out=$(printf '%s' "$out" | tr '\n' ' ')"
  sleep 3
  after=$(wc -c < "$AGENT_LOG" 2>/dev/null || echo 0)
  if [ "$rc" = "0" ] && [ "$after" -gt "$before" ]; then
    echo "$pid" > "$MARK"
    log "=== ops-overlay installed ==="
    exit 0
  fi
  sleep 5
done
log "attach failed after $tries tries"
exit 1