#!/system/bin/sh
# Empties the One UI launcher icon cache so custom icons show up. Run as root (adb shell, then su).
DB=/data/data/com.sec.android.app.launcher/databases/launcher.db
pkill -f "com.sec.android.app.[l]auncher"
sqlite3 "$DB" "select count(*) from icons;"
sqlite3 "$DB" "delete from icons;"
sqlite3 "$DB" "select count(*) from icons;"
pkill -f "com.sec.android.app.[l]auncher"
