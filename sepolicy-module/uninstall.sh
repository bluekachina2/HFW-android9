#!/system/bin/sh
# Only the SELinux rule and its boot/install markers are removed with this module. The hook's own state (hide choices,
# names, icons) lives in /data/system/hfw and is deliberately kept, so removing this module never wipes user data.
rm -f /data/system/hfw/sepolicy_ready /data/system/hfw/sepolicy_installed
exit 0
