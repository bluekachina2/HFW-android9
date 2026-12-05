<div align="center">
  <h1>HFW</h1>
  <p>An LSPosed/Vector module to rename apps, change icons, and hide apps across user profiles.</p>
  <p>
    <a href="https://github.com/everyoneexe/HFW/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/everyoneexe/HFW/build.yml?branch=main&label=Build&logo=github" alt="Build"></a>
    <a href="https://github.com/everyoneexe/HFW/releases/latest"><img src="https://img.shields.io/github/v/release/everyoneexe/HFW?label=Release" alt="Release"></a>
    <a href="https://github.com/everyoneexe/HFW/releases"><img src="https://img.shields.io/github/downloads/everyoneexe/HFW/total?label=Downloads" alt="Downloads"></a>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/everyoneexe/HFW?label=License" alt="License"></a>
  </p>
</div>

---

## Screenshots

<div align="center">
  <img src="docs/screenshots/home.png" alt="Home" width="205" />
  <img src="docs/screenshots/apps.png" alt="Apps" width="205" />
  <img src="docs/screenshots/detail.png" alt="App Detail" width="205" />
  <img src="docs/screenshots/settings.png" alt="Settings" width="205" />
</div>

## Features

HFW hooks `system_server` rather than modifying target APKs, so app data, signatures, and updates stay intact.

| Feature | Android | Scope |
|---|---|---|
| Rename apps | 8+ (8-10 untested) | Global and per-profile |
| Hide apps and Xposed modules | 11+ | Per-profile (8 configurable scopes) |
| Change app icons | 14+ (requires SELinux module); 8-13 via client-side hook, see [docs/LEGACY_ICONS.md](docs/LEGACY_ICONS.md) | Global and per-profile (including system apps) |
| Backup and restore | 8+ | Full `.zip` export and import of rules, labels, and icons |

- Supports Main, Work, Clone, and Private Space profiles.
- Detects Xposed modules automatically (classic and modern APIs), with per-app and bulk controls.
- No `INTERNET` permission; all state stays local on-device.

### Where Apps Can Be Hidden (Hide Scopes)

Each app can use the global defaults from Settings or its own custom hide mask:

- [x] **Launcher & App Drawer** — removes the app from launchers and `LauncherApps` queries.
- [x] **Suggestions** — hides the app from launcher/system app suggestions.

> [!WARNING]
> **Limitation:** this doesn't hide the app's info from the launcher's search results (e.g. the "Settings" result). A fix is in [#22](https://github.com/everyoneexe/HFW/pull/22), but it's on hold for now.

- [x] **Shortcuts** — hides pinned and dynamic app shortcuts.
- [x] **Shortcut Configs** — hides shortcut-creation screens from the widget and shortcut pickers.
- [x] **Intent Chooser** — hides the app from "Open with" disambiguation dialogs.
- [x] **Share Targets** — hides the app from the system share sheet.
- [x] **Widgets** — hides the app's widgets from the widget picker.
- [x] **Notifications** — suppresses the app's notifications (and foreground-service listener visibility).
- [ ] **More places?** — not sure what else needs to be hidden yet; open an issue if something is missing.

### Customizing Names and Icons

Names and icons work like hiding: set them globally or per profile, and reset them at any time.

- [x] **Rename** — give any app a new name; the original name is always shown inside HFW.
- [x] **Icons** — pick any image (it is cropped to a square) as an app's icon; system apps are supported too. On Android 14+ this needs the bundled SELinux module.
- [x] **Profiles** — change one profile only, or apply the name and icon to all profiles at once.
- [x] **HFW's own icon** — choose a preset or build your own with the color picker.

## Requirements

- Root with **LSPosed** or **Vector** (libxposed API 101 or newer).
- For custom icons on Android 14+: the bundled SELinux module (`hfw_sepolicy.zip`), exportable directly from the app.

## Installation

1. Install the HFW APK.
2. Enable **HFW** in LSPosed/Vector with scope set to **System Framework**, then reboot (or hot-reload on API 102).
3. *(Optional, for icon changes on Android 14+)* Open HFW, save the SELinux module zip, install it in your root manager (KernelSU / Magisk / APatch), and reboot.

## Notes

- System apps are hidden from the list by default and can be toggled in the sort menu.
- If you hide HFW itself from the launcher, open it again via **LSPosed/Vector → Modules → HFW**.
- Clearing HFW's app data removes the local icon previews (active overlays keep working until reset), so export a `.zip` backup first.

## Recovery (Boot Loop)

| Root Manager | Action |
|---|---|
| KernelSU | Press Volume Down 3+ times during boot to disable modules |
| Magisk | Boot into Safe Mode, or create `/data/adb/modules/<id>/disable` |
| APatch | Trigger Safe Mode via the power key during boot |

If needed, remove `/data/system/hfw/` to clear hook state.

## Removing HFW

Do not just uninstall: custom icons are system overlays and stay on the phone until they are unregistered.

1. Optional: **Settings → Back up**, to keep your rules.
2. **Settings → Remove module**. Icons, names and hidden apps go back to normal and the module's data in `/data/system/hfw/` is deleted. The module stays loaded but inert until the next boot.
3. Remove the SELinux rule module in your root manager, if you installed it.
4. Disable HFW in LSPosed/Vector, or uninstall the app.
5. Reboot.

## Build from Source

Requires **JDK 21** and **Android SDK (Platform 37)**.

```bash
./gradlew :app:verifyApi101Core :app:testDebugUnitTest
./gradlew assembleDebug assembleRelease
```

If you edit `sepolicy-module/`, rebuild `app/src/main/assets/hfw_sepolicy.zip` with `scripts/pack-sepolicy.sh`.

## Credits

- Built with major contributions from [@MrRaita](https://github.com/MrRaita).

- App icon letterforms are derived from the H, F, and W glyphs of [Madimi One](https://fonts.google.com/specimen/Madimi+One) by Taurai Valerie Mtake and Mirko Velimirovic (The Madimi One Project Authors), licensed under SIL OFL-1.1. The glyphs were converted to vector paths and adapted for the app icon.

## Translations

Community translations are hosted on [Crowdin](https://crowdin.com/project/everyoneexe-HFW).

## Disclaimer

Provided for personal device customization and educational purposes; use at your own risk.

## License

Licensed under the [GNU General Public License v3.0](LICENSE).
