# Custom icons on Android 8-13 (e.g. Android 9 / One UI 1)

Android 14+ changes icons with runtime resource overlays. That API does not exist on Android 9, so below Android 14 HFW
uses a different, overlay-free route. **This path has not been tested on a device by its author; treat it as experimental
and read the limits below.**

## How it works

1. The manager sends the icon (PNG, at most 192 px / 192 KB on these versions) to the hook in `system_server`, exactly as on
   Android 14+. The hook stores it in `/data/system/hfw/icons/`.
2. The hook that already renames apps (`NameHooks`) now also adds the PNG to the `metaData` of the `ApplicationInfo` it hands
   out for that package (`dev.hfw.ICON`, `dev.hfw.ICON_REV`). It always works on a copy, never on cached objects.
3. `IconClient` is loaded into every process you add to the module's scope. It hooks
   `ApplicationPackageManager.loadUnbadgedItemIcon` and `LauncherActivityInfo.getIcon(int)`; when the `ApplicationInfo` it is
   asked about carries a payload, it draws that bitmap instead of the app's own icon.

Because the picture travels inside the object the launcher already asked for, no other process reads any file and SELinux
is not involved. **The SELinux module is not needed on Android 8-13.**

## Setup

1. Install the APK, enable HFW in LSPosed, and tick **every** of these in its scope (they are recommended by default):
   `System Framework`, your launcher (One UI Home = `com.sec.android.app.launcher`), `Settings`, `System UI`.
   A launcher that is not in the scope keeps showing the original icon. Third-party launchers must be added by hand.
2. Reboot (system_server hooks load at boot), then force-stop the launcher or reboot once more after adding scope entries.
3. Open HFW, pick an app, choose an icon.

## Limits

- Only processes in the scope change. Anything that renders app icons from its own cache or through a path other than the
  two hooked methods (some OEM theme engines, Samsung Themes / icon packs, Good Lock) may keep the old picture.
- Icons are limited to 192 px / 192 KB because they cross Binder inside `ApplicationInfo`.
- Hiding apps still needs Android 11+ (unchanged).
- One UI may draw its own squircle or "icon frame" behind non-adaptive icons; that is the launcher, not HFW.
