#!/bin/sh
# OPS radar overlay installer (run as root on the head unit)
# Usage: sh install.sh [--dir DIR] [--plugin-dir DIR] [--no-plugin] [--start]
set -u
SRC_DIR=$(cd "$(dirname "$0")" 2>/dev/null && pwd)
DIR=/data/ops-overlay
PLUGIN_DIR=/data/vwhub/plugins/85-ops-overlay
START=0
REGISTER=1

while [ $# -gt 0 ]; do
  case "$1" in
    --dir) [ $# -ge 2 ] || { echo "missing --dir value"; exit 2; }; DIR=$2; shift 2 ;;
    --plugin-dir) [ $# -ge 2 ] || { echo "missing --plugin-dir value"; exit 2; }; PLUGIN_DIR=$2; shift 2 ;;
    --no-plugin) REGISTER=0; shift ;;
    --start) START=1; shift ;;
    -h|--help) echo "usage: sh install.sh [--dir DIR] [--plugin-dir DIR] [--no-plugin] [--start]"; exit 0 ;;
    *) echo "unknown arg: $1"; exit 2 ;;
  esac
done

if [ "$(id -u 2>/dev/null || echo 1)" != "0" ]; then
  echo "run as root"; exit 1
fi
for f in ops-overlay-agent.jar attach-loader.jar boot.sh run.sh manifest; do
  [ -f "$SRC_DIR/$f" ] || { echo "missing $SRC_DIR/$f"; exit 1; }
done

mkdir -p "$DIR" || exit 1
if [ -f "$DIR/ops-overlay-agent.jar" ] || [ -f "$DIR/boot.sh" ]; then
  BACKUP="$DIR/backup-$(date '+%Y%m%d-%H%M%S')"
  mkdir -p "$BACKUP" 2>/dev/null || true
  for f in ops-overlay-agent.jar attach-loader.jar boot.sh run.sh manifest; do
    [ -f "$DIR/$f" ] && cp -f "$DIR/$f" "$BACKUP/$f" 2>/dev/null || true
  done
fi
cp -f "$SRC_DIR/ops-overlay-agent.jar" "$DIR/ops-overlay-agent.jar" || exit 1
cp -f "$SRC_DIR/attach-loader.jar" "$DIR/attach-loader.jar" || exit 1
cp -f "$SRC_DIR/boot.sh" "$DIR/boot.sh" || exit 1
cp -f "$SRC_DIR/run.sh" "$DIR/run.sh" || exit 1
cp -f "$SRC_DIR/manifest" "$DIR/manifest" || exit 1
chmod 755 "$DIR/boot.sh" "$DIR/run.sh"
chmod 644 "$DIR/ops-overlay-agent.jar" "$DIR/attach-loader.jar" "$DIR/manifest"

if [ "$REGISTER" = "1" ]; then
  mkdir -p "$PLUGIN_DIR" || exit 1
  cp -f "$SRC_DIR/run.sh" "$PLUGIN_DIR/run.sh" || exit 1
  cp -f "$SRC_DIR/manifest" "$PLUGIN_DIR/manifest" || exit 1
  chmod 755 "$PLUGIN_DIR/run.sh"
  chmod 644 "$PLUGIN_DIR/manifest"
  echo "registered vwhub plugin: $PLUGIN_DIR"
fi

sh -n "$DIR/boot.sh" || { echo "boot.sh syntax error"; exit 1; }
sh -n "$DIR/run.sh" || { echo "run.sh syntax error"; exit 1; }
echo "installed: $DIR"

if [ "$START" = "1" ]; then
  rm -f /tmp/ops-overlay.done /tmp/ops-overlay.log
  nohup /bin/sh "$DIR/boot.sh" >/dev/null 2>&1 &
  echo "started in background, log: $DIR/boot.log"
else
  echo "next: reboot or run: sh $DIR/boot.sh &"
fi
exit 0