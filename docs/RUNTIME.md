# Runtime payloads

The Android application is derived from [WinXclipse v0.9.6](https://github.com/avavo/WinXclipse/releases/tag/v0.9.6). Its prebuilt guest runtimes, graphics wrappers and support libraries retain their individual licenses. The application license does not replace those licenses.

The public edition changes three compressed runtime assets:

| Asset | Public-edition change | SHA-256 |
| --- | --- | --- |
| `container_pattern_common.tzst` | Removed 63 font entries with mixed or unclear provenance. Added Noto Sans CJK SC and its OFL notice. `Arial.TTF` and `arial.ttf` are compatibility links to the unmodified Noto font. Replaced 18 file-type icons with an original generic document icon. | `a524123a7088cb612b5dc86356ccd5474db588432f4559d9247232e7a8a9d0d2` |
| `imagefs.tzst` | Removed the 18 fonts in the `usr/share/fonts/truetype/ms` directory. Added Noto Sans CJK SC and its OFL notice; retained the existing DejaVu fonts. | `1e55f40c2ec283a26d50163ffdf69957b12a9890e5d0701d7db78008a74e1509` |
| `pulseaudio.tzst` | Updated PulseAudio runtime and AAudio sink components from the 1.7.3 engineering snapshot. Selected corresponding source and notices are in `tools/PulseSource`. | `c11ca276433ddfdc056db8c45cd2733f672b7664972b7297ed72eb203a48b46f` |

The first two changed archives were read back in full. Their member payloads were decoded and the new font was checked against the downloaded original. The image filesystem contains no populated personal home directory. The Wine prefix template uses the generic `xuser` account, `LOCALHOST` computer name and empty registered-owner fields.

Noto Sans CJK SC is the unmodified `Sans/OTF/SimplifiedChinese/NotoSansCJKsc-Regular.otf` from [notofonts/noto-cjk](https://github.com/notofonts/noto-cjk/tree/f8d157532fbfaeda587e826d4cd5b21a49186f7c), revision `f8d157532fbfaeda587e826d4cd5b21a49186f7c`. Its SHA-256 is `2c76254f6fc379fddfce0a7e84fb5385bb135d3e399294f6eeb6680d0365b74b`. The SIL Open Font License is included in each changed runtime and in `app/src/main/assets/licenses/Noto-CJK-OFL.txt`. Renaming filesystem links does not change the font's internal names or contents.

Wine's own replacement fonts under `share/wine/fonts` in the Proton packages remain unchanged. Upstream source projects include [Wine](https://gitlab.winehq.org/wine/wine), [Proton](https://github.com/ValveSoftware/Proton), [Box64](https://github.com/ptitSeb/box64), [FEX](https://github.com/FEX-Emu/FEX), [Mesa](https://gitlab.freedesktop.org/mesa/mesa), [DXVK](https://github.com/doitsujin/dxvk), [DXVK Sarek](https://github.com/pythonlover02/dxvk-sarek), [PulseAudio](https://gitlab.freedesktop.org/pulseaudio/pulseaudio), and [PRoot](https://github.com/proot-me/proot). Preserve the packaged notices and source references when redistributing these components.

The optional standalone BusyBox binary is Alpine `busybox-static` `1.37.0-r21`, under GPL-2.0. Its license is in `assets/linux/LICENSE.txt`; the corresponding Alpine source and packaging archive is supplied separately with the release as `busybox-1.37.0-r21-alpine-sources.tar.gz`.

The Compatibility Lab samples carry separate notices in `assets/desktop/lab`. These include MIT, BSD and LLVM notices and open-source Apple `text_cmds` material. The samples do not include an Apple SDK, Apple operating-system image, Apple framework or proprietary commercial application. Their source build inputs remain in `tools/Lab`.

The inherited `wt_210k_G.sf2` soundfont retains its supplied CC-BY-3.0 license at `assets/soundfonts/wt_210k_G_LICENSE.txt`. Its upstream distribution reference is [Musical Artifacts 1517](https://musical-artifacts.com/artifacts/1517); embedded original copyright metadata is preserved.
