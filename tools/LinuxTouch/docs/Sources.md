# Sources and distribution scope

## Selected inputs

The first compatibility case uses the original [Alpine v3.21 aarch64 executable](https://pkgs.alpinelinux.org/package/v3.21/community/aarch64/lbreakouthd) and the [matching data package](https://pkgs.alpinelinux.org/package/v3.21/community/aarch64/lbreakouthd-data). They are pinned to **1.1.9-r0**. The [Alpine recipe and patches](https://github.com/alpinelinux/aports/tree/9aa6c7a30e30598c5fa9d9d3f82f2c19294b98d6/community/lbreakouthd) refer to Michael Speck's [upstream 1.1.9 source archive](https://sourceforge.net/projects/lgames/files/lbreakouthd/lbreakouthd-1.1.9.tar.gz). The executable and its content receive no game-logic changes. A separate adapter maps display, input, audio availability and resource locations for these fixed profiles.

| Input | SHA-256 |
|---|---|
| Alpine lbreakouthd 136,557 bytes | `3ca545d51e26d23ea52341d068714392bc418c766826c8cb7cacbe95f1b04cbd` |
| Alpine lbreakouthd-data 3,755,229 bytes | `90945eeabf9f16df3bbe713cc564d7b573fff99c6c8aafaeb4c10ac74400b271` |
| Original Linux ELF | `b21f8bcf66b4419b510f2738edf3b29e905281eec955760123df28e58afe5c73` |
| Upstream 1.1.9 source | `1c8cd9707ff2181457ffd53216e472bac024ce0ce144490c44d68ffbabd00be1` |
| Local display adapter | `d128ac15f16b9cc20c1114657b68070617d61987cd6bb433d34dd752712e5c0f` |
| Local Ink pad ELF | `b76392bb9060b1b1a6e0e8a104f38073483430aa0e7cbc6e1db85fcc5d46f8c4` |

- [All source package URLs](../input/alpine.json) and [selected file digests](../input/members.json) bind the developer inputs. [The public key](https://alpinelinux.org/keys/alpine-devel@lists.alpinelinux.org-616ae350.rsa.pub) is also [included](../input/alpine.pub) and pinned independently.
- [Source receipts](../evidence/sources.json) record the game archive, source entry point, patches and notice files. Its archive and three patch digests were checked against APKBUILD SHA-512 entries. [Origins](../evidence/origins.json) maps runtime packages to the Alpine build commits. [The download check](../evidence/upstream.json) observed all 21 locked archives totaling 31,404,421 bytes. Their availability can change.
- [Runtime closure](../evidence/needed.json) records the direct ELF dependencies. The profile uses the XL copy of the loader, SDL2, FreeType, libpng, zlib, PCRE2, bzip2 and two Brotli libraries. The private variant adds the three SDL extension libraries, libintl, the GCC and C++ runtimes, HarfBuzz, Graphite2 and GLib. The APK only needs the nine individual shared file hashes. The editor's own code separately validates its current ZIP.
- The adapter uses [SDL2 software rendering](https://wiki.libsdl.org/SDL2/SDL_RenderReadPixels) and input events. Whole-surface conversion costs CPU even when the pipe transmits fewer rows. Retest any change to hardware, mode, SDK, loader or ABI. The current main app targets API 28. [Android's execution restrictions for newer targets](https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission) require a fresh deployment review before changes to the target.

## Notices

Alpine's game and data metadata say GPL-2.0-or-later. Upstream `src/main.cpp` names GPL-3.0-or-later and `COPYING` supplies GPL version 3. This difference is recorded in [the in-app notice](../app/src/main/assets/wdtouch-NOTICE.txt). Keep Michael Speck's credits, [the upstream license](../licenses/GPL3.txt), [theme credits](../licenses/CREDITS.txt) and [Source Sans Pro OFL](../licenses/OFL.txt) together with the original package inputs for any private evaluation.

The ZIP carries the new source, two locally built outputs, notices, hashes, tests and the integration patch. It contains no upstream game executable, art, game frame, data archive, shared dependency binaries or signed Android package. The existing `wdxl-notices.txt` remains required. The optional Alpine assets are developer-only, assembled from the original packages on an explicit request. This is a technical evaluation. No public redistribution clearance is asserted.

Before any broader delivery, the product owner should review the effective terms for the game, data, fonts and libraries together with the host's distribution model. Verify complete corresponding source and build materials, the license text for each shipped component, the applicable GCC runtime exception and any LGPL relinking arrangements. Links and SHA-256 receipts alone do not represent a complete source delivery. The default Ink path leaves the optional third-party program and libraries out of the APK.
