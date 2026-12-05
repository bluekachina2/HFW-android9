#!/system/bin/sh
DIR=/data/system/hfw
INSTALLED="$DIR/sepolicy_installed"
BOOT_ID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
VER=$(grep '^versionCode=' "$MODPATH/module.prop" 2>/dev/null | cut -d= -f2)

mkdir -p "$DIR"
chown 1000:1000 "$DIR" 2>/dev/null
chmod 0711 "$DIR" 2>/dev/null

printf '%s:%s\n' "${VER:-0}" "${BOOT_ID:-0}" > "$INSTALLED"
chown 1000:1000 "$INSTALLED" 2>/dev/null
chmod 0644 "$INSTALLED" 2>/dev/null
