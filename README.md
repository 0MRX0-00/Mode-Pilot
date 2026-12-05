<p align="center">
  <img src="design/modepilot-logo.svg" alt="ModePilot Logo" width="460" />
</p>

<p align="center">
  <img alt="Android minSdk 29" src="https://img.shields.io/badge/Android-minSdk%2029%20%7C%20targetSdk%2036-00D4AA?style=flat-square" />
  <img alt="Kotlin & Jetpack Compose" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-38BDF8?style=flat-square" />
  <img alt="Privileged Bridge: Shizuku" src="https://img.shields.io/badge/Privileged%20Bridge-Shizuku%2013.1.5-1E293B?style=flat-square" />
  <img alt="License: Apache 2.0" src="https://img.shields.io/badge/License-Apache%202.0-F59E0B?style=flat-square" />
</p>

# ModePilot

**ModePilot** is a local-only, automatic Android gaming companion built and tuned for **Android 16 / OriginOS 6 (iQOO Z9 5G)** using **Shizuku** instead of root. Once required permissions are granted, ModePilot automatically discovers installed games, detects when a game enters the foreground, applies shared session optimizations, and restores pre-session values after the game completely exits or is force-stopped.

## Features

- **Automatic Game Discovery & Detection**: Discovers installed launchable games using `ApplicationInfo.CATEGORY_GAME`, legacy `FLAG_IS_GAME`, game engine metadata, and known game package/installer signals—updating automatically on app start, resume, and package install/removal broadcasts.
- **Adaptive Battery-Conscious Monitoring**: Uses incremental `UsageStatsManager.queryEvents` checks without wake locks:
  - Screen off (idle): polling pauses until screen-on/unlock.
  - Screen on (idle): 5s base interval, temporarily shortening to 2s for 15s after unlock or app transitions.
  - Active session: 4s Shizuku process verification (15s when screen off).
- **Automatic Session Setup (No Manual Per-Game Toggles)**:
  - Suspends eligible non-game user apps (`pm suspend --user`) and unsuspends them on exit.
  - Force-stops eligible non-game user apps (`am force-stop`) with suspension fallback; protects all discovered games, launchers, keyboards, dialer/emergency, accessibility services, Shizuku, and ModePilot itself.
  - Applies the highest supported display refresh rate (`peak_refresh_rate` / `min_refresh_rate`) and verifies read-back.
  - Reduces system animation scales (`0.5x`) and restores exact pre-session values.
  - Enables Priority Do Not Disturb (when DND Access is granted) and restores the previous interruption filter.
- **Game-Only Internet (Local On-Device VPN)**: Routes only other non-system user-installed apps into a local blackhole TUN interface (`10.215.0.1/32` and `fd00:215::1/128`) via Android's `VpnService`, keeping the active game and core Android system services connected.
- **Crash & Reboot Recovery**: Atomically persists pre-session state to `active_session.json` before changing settings and reconciles incomplete sessions on app restart or `BOOT_COMPLETED`.

## Requirements

- **Android 10+** (`minSdk = 29`, `targetSdk = 36` / Android 16).
- **Shizuku** (`moe.shizuku.privileged.api`, started via Wireless Debugging or ADB—no root required) for app suspension, force-stop, display/animation settings, and process-exit verification.
- **User-Granted Android Permissions**:
  - **Usage Access** (`PACKAGE_USAGE_STATS`) for foreground game detection.
  - **Notifications** (`POST_NOTIFICATIONS`) for ongoing monitoring/session status and **Stop session and restore**.
  - **Do Not Disturb Access** (`ACCESS_NOTIFICATION_POLICY`, optional) for automatic DND.
  - **Local VPN Consent** (`VpnService.prepare`, optional) for Game-Only Internet.

## Local VPN & Privacy Behavior

- **100% On-Device**: ModePilot declares **no `INTERNET` permission**, runs no remote servers, collects no analytics or personal telemetry, creates no user accounts, and disables cloud/device backups (`allowBackup="false"`).
- **Visible Local VPN**: When Game-Only Internet is enabled for a session, Android displays the standard VPN indicator and lists **ModePilot Game-Only Lock** in Android's VPN settings. No remote VPN server or third-party VPN provider is used.
- **Conflict Safety**: If another VPN is already active (`TRANSPORT_VPN`), ModePilot skips starting its local VPN so your existing VPN connection is not disrupted.
- **System Traffic**: Core Android system services, carrier/IMS, and system packages are excluded from the local blocklist so calls and system connectivity continue working.

## Build & Install

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Editable logo and icon SVG sources are located in [`design/`](design/).

## Known Limitations (Android 16 & OriginOS 6)

- **Unknown Process State Without Shizuku**: Android hides third-party process liveness from normal apps; if Shizuku disconnects during a session, ModePilot reports `State unknown` and relies on **Stop session and restore**.
- **One-Time Force-Stop**: `am force-stop` cannot reopen stopped apps on restore; reversible background control relies on `pm suspend` / `pm unsuspend`.
- **OriginOS 6 Overrides**: OriginOS 6 per-app refresh rules or iQOO Ultra Game Mode may override system `peak_refresh_rate`, and aggressive OEM battery optimization may kill background monitoring unless the user enables *High background power consumption* in App Info.

## License & Notices

Licensed under the **Apache License, Version 2.0** — see [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE).
