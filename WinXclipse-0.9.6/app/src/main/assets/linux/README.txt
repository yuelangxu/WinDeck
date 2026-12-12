WinDeck command line
====================

This optional local command runner starts BusyBox ash on the device's
Android Linux kernel. It uses no other app, VM or distribution. Commands
run with WinDeck's app permissions and can change its files. Enter only
commands you trust. The desktop working directory is not a sandbox.

Each submission starts a fresh non-interactive shell in Library/Desktop.
Use "sh script.sh" to run a trusted shell script. stdin is closed. The
runner limits each submission to 12 seconds and 64 KiB of combined output.
The executable is for ARM64 devices. Its installation requires an Android
policy that permits execution from this app's private files directory.

Bundled executable
------------------

busybox-arm64.bin is unmodified bin/busybox.static from Alpine Linux
v3.22 main/aarch64, busybox-static 1.37.0-r21, GPL-2.0-only.
Copyright belongs to the BusyBox authors. See AUTHORS.txt and LICENSE.txt.
See the musl, utmps and skalibs copyright notices for accompanying terms.
This software comes without warranty.

Package information
https://pkgs.alpinelinux.org/package/v3.22/main/aarch64/busybox-static
https://dl-cdn.alpinelinux.org/alpine/v3.22/main/aarch64/busybox-static-1.37.0-r21.apk

Package SHA-256
0abd6363fa000084690b08e3df5500c3ea890a641d6807666c06ad2b0fa60541
Alpine package signing key
https://alpinelinux.org/keys/alpine-devel@lists.alpinelinux.org-616ae350.rsa.pub
Signed data archive SHA-256
bc5775963cbe98f4c7141b29383397519ca08d136ec66cdce544856f91674f8d
ELF file SHA-256 (1,115,944 bytes)
5b64e6ff24110ba9018b0f175668de57ad706b1cf0f1ef47fb31d6688f9a9391

Source code
-----------

Distribute the corresponding source archive alongside the WinDeck APK.
busybox-1.37.0-r21-alpine-sources.tar.gz contains the upstream source
tarball and Alpine's packaging files, build recipe, configuration and
patches. Its SHA-256 is
1c95a7c77b0d36ab40fa2d5d4c3251bf2bb73221cc68a3db294123f585b922f8

https://busybox.net/downloads/busybox-1.37.0.tar.bz2
https://github.com/alpinelinux/aports/tree/25f5fb6a37f4d6e90ed7605f669d419effd6eff2/main/busybox
https://busybox.net/license.html

For the Alpine build, use the main/busybox directory in the source
archive with Alpine v3.22 aarch64 and abuild. The static build in
APKBUILD produces the binary installed by the busybox-static subpackage.
