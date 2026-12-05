#!/system/bin/sh
MODDIR=${0%/*}
DIR=/data/system/hfw
MARKER="$DIR/sepolicy_ready"
BOOT_ID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
VER=$(grep '^versionCode=' "$MODDIR/module.prop" 2>/dev/null | cut -d= -f2)

mkdir -p "$DIR"
chown 1000:1000 "$DIR" 2>/dev/null
chmod 0711 "$DIR" 2>/dev/null

printf '%s:%s\n' "${VER:-0}" "${BOOT_ID:-0}" > "$MARKER"
chown 1000:1000 "$MARKER" 2>/dev/null
chmod 0644 "$MARKER" 2>/dev/null
