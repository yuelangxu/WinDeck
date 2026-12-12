# Bundled iOS example sources

This directory contains the build inputs for Basic, Pressure, Temperature, Rating, Meter, Track, PixelDesk and the four bundled QOI images. The source was taken from the matching WinDeckIOS 0.7 delivery archive. All seven IPA files and four QOI files were rebuilt and compared byte for byte with the captured WinDeck 1.7.3 assets.

Original third-party sources, fixed upstream revisions and licenses are preserved in `third_party`. `samples` contains the local programs and original framework declarations. No Apple SDK or proprietary Apple framework is included.

On Windows, set `ANDROID_HOME` to an Android SDK containing NDK 28.0.13004108, then run Python 3.11 or later:

```powershell
py -3 tools/Lab/iosapps/Build.py
```

The builder uses the NDK's Clang and LLD to emit the narrow guest programs supported by WinDeck. It does not sign or install them. Each run creates a fresh folder under the repository's ignored `work/ios-examples-*` path; use `--out` to select another fresh build directory. The upstream generator cache under this directory's `work` folder is also ignored.

The included programs demonstrate a limited compatibility subset. Their successful execution does not imply compatibility with arbitrary iOS applications.
