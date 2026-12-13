# WinDeck

WinDeck is an experimental ARM64 Android desktop for selected Windows applications and games, with a file manager, resizable windows and an embedded compatibility lab for a limited set of macOS and iOS programs.

This public edition is based on a captured **1.7.3** engineering snapshot. Version **1.7.3-public.2** replaces private-evaluation artwork and system sound recordings, removes workstation details and excludes development tests and recordings.

## Download

[Download the public APK and source assets](https://github.com/yuelangxu/WinDeck/releases/tag/v1.7.3-public.2). Install the ARM64 APK on Android 8.0 or later. The APK already includes its runtime data. Source builds restore the verified runtime ZIP from this Release through `runtime-assets.json` and `Initialize-Runtime.ps1`.

The public APK uses the same generic signing key as earlier public editions, so it can update those public editions. It cannot update private builds signed with a different key. Back up your data before switching signing identities. Never publish the `private` folder.

## Changes in 1.7.3-public.2

- Native Android taskbar, menus, flyouts and window sizing/positioning improvements.
- Aero, XP and Mac-inspired desktop layouts with public-edition original artwork and animated wallpapers.
- Wine popup/menu geometry fixes and refreshed desktop and file-manager behavior.
- Android Space helpers for an authorized emulator, with program windows and explicitly confirmed shared-file transfers.
- Additional open-source Linux utilities and iOS compatibility-lab examples.
- Refreshed native desktop controls, sound settings, Linux Ink and Lite XL integrations, two more iOS examples, and Android split-package verification.
- The public build uses newly generated original media for the Windows 11-style theme and all new system cues. The optional third-party Linux game and its archives are excluded pending a complete source and distribution review; the built-in Ink pad remains available.

This release is built from an immutable engineering snapshot captured on 2026-12-13 at 05:37 UTC. The captured build inputs were hashed again after copying and did not change during capture. Later edits in the development workspace belong to a future release.

## Compatibility

- Windows programs use the Wine/Proton and Box64 stack inherited from WinXclipse/Winlator. Compatibility and speed depend on the device, driver and application.
- The desktop provides file navigation, downloads, document handling, window movement and resizing.
- The Mac and iOS lab interprets a narrow supported subset used by the included open-source examples. It does not provide general compatibility with modern commercial Mac or iOS software. No Apple operating system, SDK or firmware is bundled.
- The optional Android-window helper requires an authorized ADB connection to a computer. Start `Android Windows.cmd` or `tools/Start-AndroidWindows.ps1`.

The APK intentionally targets Android API 28 because this runtime executes binaries from app data. For Android Space, set `LDPLAYER_HOME` or pass `-InstallDir` to your own LDPlayer installation before running `tools/Start-AndroidSpace.ps1`. It requires an authorized Android device and emulator; no account credentials are bundled.

Some native libraries retain 4 KB alignment, so devices requiring 16 KB compatibility may fail. This is a sideloaded research build; 60 FPS and broad game compatibility have not been established.

## Build on Windows

Install JDK 17 and Android SDK platform 35 with build-tools 35.0.0. Set `JAVA_HOME` and `ANDROID_HOME` (or `ANDROID_SDK_ROOT`). Gradle 8.14 is bootstrapped with a verified wrapper.

```powershell
.\Initialize-Runtime.ps1
.\New-Key.ps1
.\Build.ps1
```

`Initialize-Runtime.ps1` downloads the versioned runtime ZIP, verifies its hash and every extracted file. For an offline copy, pass `-ArchivePath PATH_TO_RUNTIME_ZIP`. Large compressed runtime assets live in the Release rather than Git history. The APK output is `WinXclipse-0.9.6/app/build/outputs/apk/release/app-release.apk`.

`Build.ps1 -Offline` uses an existing Gradle/dependency cache. Each developer controls their own signing key. Keep it to publish compatible updates.

## Source layout

| Path | Contents |
| --- | --- |
| `WinXclipse-0.9.6/app/src/main/java` | Android application, desktop bridge and compatibility engines |
| `WinXclipse-0.9.6/app/src/main/cpp` | Native runtime source |
| `WinXclipse-0.9.6/app/src/main/assets/desktop` | Desktop UI and licensed guest examples |
| `tools/Lab` | Source and build tools for bundled guest examples, including the new iOS examples in `tools/Lab/iosapps` |
| `tools/ApkVerifier` | Source of the bundled APK signature verification adapter |
| `tools/PulseSource` | Selected corresponding source and notices for the updated PulseAudio components |
| `tools/WinSwitch`, `tools/D3D11`, `tools/Orbit.cpp` | Windows integration and built-in diagnostic/demo programs |
| `docs` | Public export, artwork and runtime provenance |

Native `libwinlator.so` can be rebuilt separately with `tools/RebuildWinlator.py` using Android NDK 28, CMake, Ninja and Khronos OpenXR headers. It verifies exports before producing an isolated result. The default Android build packages the recorded native libraries.

## License and credits

The application is GPL-3.0; included components retain their own licenses. See [LICENSE](LICENSE), [third-party notices](WinXclipse-0.9.6/THIRD_PARTY_NOTICES.md), [original artwork](docs/ARTWORK.md), [1.7.3 theme artwork](docs/ARTWORK-173.md), [updated public media](docs/ARTWORK-174.md), [runtime provenance](docs/RUNTIME.md) and [public export policy](docs/PRIVACY.md).

This project builds on WinXclipse, Winlator, Wine/Proton, Box64, DXVK, GameNative, scrcpy and the other credited upstream projects. Original copyright and author notices are preserved. Microsoft, Apple, Steam and GOG marks belong to their respective owners; WinDeck is independent of them.
