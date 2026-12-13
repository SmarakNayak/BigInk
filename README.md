<div align="center">
  <img src="docs/img/inkos.svg" alt="BigInk" height="56">
  <h1>BigInk</h1>
  <p><b>A text-first, e-ink tuned Android launcher for the Bigme HiBreak Pro.</b><br>
  A personal fork of <a href="https://github.com/MercShen/BinkOS">Bink OS</a> (which forks <a href="https://github.com/gezimos/inkOS">inkOS</a>), adding HiBreak Pro hardware fixes, system-wide gestures, a VoWiFi status indicator, and a built-in App &amp; Website Blocker.</p>
  <p>
    <a href="DOCUMENTATION.md">Documentation</a> ·
    <a href="https://github.com/SmarakNayak/BigInk">GitHub</a>
  </p>
  <p>
    <a href="README.md">English</a> · <a href="README.zh-CN.md">简体中文</a>
  </p>
  <table>
    <tr>
      <td align="center">
        <img src="docs/img/bink/home-gameboy.jpg" height="360" alt="Home screen"><br>
        <sub>Text-first home — freely place your home apps where you want them</sub>
      </td>
      <td align="center">
        <img src="docs/img/bink/layout-editor.jpg" height="360" alt="Layout editor"><br>
        <sub>Live layout editor — margins, offsets, hold-to-repeat steppers</sub>
      </td>
    </tr>
    <tr>
      <td align="center">
        <img src="docs/img/bink/short-swipe-zone.png" height="300" alt="Short swipe zone editor"><br>
        <sub>Short swipe zone — short swipe gestures register only where you want them</sub>
      </td>
      <td align="center">
        <img src="docs/img/bink/gestures-panel.png" height="300" alt="Gestures quick panel"><br>
        <sub>Gestures quick panel — Try out and customize the short swipe area in edit mode</sub>
      </td>
    </tr>
    <tr>
      <td align="center">
        <img src="docs/img/bink/app-icon-style.jpg" height="300" alt="App icon style and shape"><br>
        <sub>Icon style — text-only or icons, with a live preview</sub>
      </td>
      <td align="center">
        <img src="docs/img/bink/app-picker.jpg" height="300" alt="Widget picker"><br>
        <sub>Widget picker — search by name, paged navigation for e-ink</sub>
      </td>
    </tr>
    <tr>
      <td align="center">
        <img src="docs/img/bink/extras.png" height="300" alt="E-ink extras"><br>
        <sub>Bigme refresh, animation style &amp; Smart Refresh switches</sub>
      </td>
      <td align="center">
        <img src="docs/img/bink/settings-language.jpg" height="300" alt="Language picker"><br>
        <sub>Settings — app language, 简体中文 included</sub>
      </td>
    </tr>
  </table>
</div>

BigInk keeps inkOS and Bink OS's text-first e-ink launcher foundation and layers on daily-driver fixes and focus tools specifically for the **Bigme HiBreak Pro**.

## What BigInk adds (on top of Bink OS)

### Built-in App & Website Blocker (`Settings → App Blocker`)
A lightweight, offline focus blocker integrated directly into BigInk's existing `ActionService` (no VPN, no cloud account, no background polling outside browsers):
- **Quiet Hours (Full Block)** — completely blocks all apps and websites on your banlist during a configurable schedule (defaults to **9:00 PM – 9:00 AM**, supports overnight wrap-around and daytime ranges).
- **Shared Daily Time Limit** — a single configurable daily budget (default **30 min/day**, `5m`–`4h`) shared across every app and website on the banlist. Tracks foreground time in real time, pauses automatically when the screen locks, and kicks you straight to Home with a high-contrast e-ink **Blocked** screen the instant time runs out or quiet hours begin.
- **Website Blocker** — blocks domains (and all subdomains, e.g. `m.`, `old.`, `www.`) in Chrome, Firefox, Brave, Edge, Vivaldi, Opera, DuckDuckGo, Samsung Internet, Kiwi, Cromite, and EinkBro, with 1-tap quick-add suggestions and automatic URL normalization.
- **High-contrast e-ink banlist picker** — solid filled checkboxes, bold labels, inverted `BANNED` tags, `All` / `Selected` filter pills, search, and explicit Save.
- **Rules lock & hidden Emergency Snooze** — while a block is active (during quiet hours or once the daily budget is spent), weakening or disabling rules is locked (adding new items is still allowed). An **Emergency snooze** tucked at the bottom of App Blocker settings temporarily pauses blocking (default `10m`, configurable `5m`–`30m`), unlocked only by manually typing out a motivational pledge word-for-word (pasting is rejected).

### System-wide Edge Back & Bigme Control Center
- **Edge-swipe Back overlay** — full-height left/right edge strips managed by `ActionService` so back swipes work reliably everywhere (including Bigme's notification shade and Control Center). Non-swipe taps and drags on the edge strip are replayed cleanly into the app underneath.
- **Native Bigme Control Center** — Quick Settings gesture actions open Bigme's Control Center reliably, even from fullscreen apps where the status bar is hidden.
- **Status bar visible on home by default** — lets Bigme's native left/right top pull-down gestures (notifications vs. Control Center) work on a single swipe.

### HiBreak Pro Haptics & VoWiFi Indicator
- **HiBreak Pro ERM motor haptics** — uses `VibrationAttributes.USAGE_TOUCH` on API 33+, detects missing amplitude control, and scales spin-up duration so haptics actually fire across home apps, drawer, gestures, and edge back.
- **VoWiFi status bar indicator** — renders a crisp Wi-Fi Calling icon attached to SystemUI's status bar window (hiding/showing in sync with the bar) when `ServiceState` reports active IWLAN/ePDG registration, working around Bigme's `MtkSystemUI` hardcoding `volteIcon = 0`.
- **Wi‑Fi calling after a restart** — Vodafone AU rejects (SIP 403) Wi‑Fi calling registrations made before the first unlock: MediaTek's IMS stack can't send the location the network asks for until Google's network location provider starts. After a 403 the modem stops trying on every network until the radio is reset. The VoWiFi icon is crossed out in that state; toggle airplane mode on and off (after unlocking) to fix it.

### Device Helpers & Reproducible Builds
- **Nix build shell (`shell.nix`)** — pinned JDK 17, Android SDK 36, `aapt2` override, and persisted `ANDROID_USER_HOME` (`../.android`) so debug signing keys survive NixOS reboots.
- **Volume slider fix script (`tools/fix-bigme-volume.sh`)** — extracts and restores the factory `com.xrz.standby` APK from `/system/app/xSettings/xSettings.apk` if Bigme's silent updater pushes a version that breaks the volume slider.

---

## Inherited from Bink OS

### Bigme HiBreak integration
These features are available on Bigme HiBreak series devices. (*Page-turn animations require firmware above 3.4.0; if you don't see **page-turn animations** in Bigme's E-ink center, they won't work.*)
- **Vendor GC16 full refresh** — use the vendor's GC16 full refresh instead of the app's own full-screen flash, which cuts ghosting.
- **Refresh animation** — use the Bigme e-ink page-turn effect while navigating; Directional and Circular Ripple styles. (*Animations are only visible in Regal mode; set page-turn animations to "None" in E-ink center to avoid direction conflicts.*)
- **Smart Refresh Mode** (Settings → Extras, off by default) — switches the vendor's refresh mode to Extreme while scrolling or dragging in edit mode and the short-swipe zone editor, then restores your previous mode on exit.

### Gestures & Layout
- **Short swipe area** — restrict page-turn short swipes to a configurable band so system edge gestures don't conflict.
- **Reverse long swipe closes** — surfaces opened with a long swipe close with the opposite long swipe.
- **Home app placement** — drag and drop home apps freely, or fine-tune margins and vertical offsets in edit mode.
- **Localization** — full English and Simplified Chinese (`zh-CN`) support with an in-app language picker (`python tools/check-locales.py` keeps EN/ZH keys in sync).
- **Quality-of-life** — ZIP backup & restore (including custom fonts, wallpapers, and App Blocker settings), searchable allowlists, paged e-ink navigation, Pinyin search in the app drawer, widget picker, and icon customization.

## Build & Install

### With Nix (recommended on NixOS)
```bash
nix-shell --run "./gradlew testDebugUnitTest assembleDebug"
adb install -r app/build/outputs/apk/debug/app.bigink_*-Debug.apk
```

### Standard Gradle
Needs Android SDK 36 and JDK 17:
```bash
./gradlew assembleRelease
```

Release signing reads `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` from the environment (see `tools/sign-release.ps1` if using an external `keystore.properties`).

Requires Android 8.0+ (API 26); VoWiFi indicator requires Android 12+ (API 31) and `READ_PHONE_STATE`.

## Credits

BigInk is a fork of [Bink OS](https://github.com/MercShen/BinkOS) by MercShen, which is itself a fork of [inkOS](https://github.com/gezimos/inkOS) by gezimos (descending from mLauncher / oLauncher). App & Website Blocker design inspired by [Nudge](https://github.com/astraedus/nudge) and AppBlock.

Licensed under GPL-3.0, same as upstream.
