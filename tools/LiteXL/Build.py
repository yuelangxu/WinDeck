"""Reproduce the Lite XL display payload from the verified stock materials.

Normal builds reuse the packaged bridge. Specify --include with the Alpine
3.21 aarch64 musl, Lua 5.4 and SDL2 development include directory to rebuild
the Linux display module with the Android NDK 28 LLVM tools. No device needed.
"""
from pathlib import Path
import argparse, hashlib, io, os, subprocess, tempfile, zipfile, runpy

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MAIN = ROOT / "WinXclipse-0.9.6/app/src/main"
ASSET = MAIN / "assets/wdxl-runtime.zip"
CATALOG = MAIN / "java/com/winlator/cmod/DeskXLCatalog.java"
EMOJI = "data/fonts/NotoEmoji.ttf"
EMOJI_PIN = "de6c18832938afc99caf132b39d6a30a19bac7f2e812e28db2535b4608d27551"
ORIGINAL = "9896d745dc67a02febe170f44b4313ac32edd20225629a722b4ec29b3ea25230"
BRIDGE = "lib/wdbridge.so"
PROFILE = "data/wd_entry.lua"


def sha(blob):
    return hashlib.sha256(blob).hexdigest()


def compile_bridge(files, inc):
    compiler = Path(os.environ["ANDROID_HOME"]) / "ndk/28.0.13004108/toolchains/llvm/prebuilt/windows-x86_64/bin"
    work = ROOT / "work"
    work.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=work) as root:
        dest = Path(root)
        obj = dest / "bridge.o"
        output = dest / "wdbridge.so"
        deps = []
        for key in ("lib/libSDL2-2.0.so.0", "lib/liblua-5.4.so.0", "ld-musl-aarch64.so.1"):
            file = dest / Path(key).name
            file.write_bytes(files[key])
            deps.append(file)
        subprocess.run([compiler / "clang.exe", "--target=aarch64-linux-musl", "-std=c11", "-Oz", "-DNDEBUG",
                        "-Wall", "-Wextra", "-Werror", "-DSDL_DISABLE_ARM_NEON_H", "-fPIC", "-fvisibility=hidden",
                        "-nostdinc", "-isystem", inc, "-isystem", inc/"SDL2", "-isystem", inc/"lua5.4",
                        "-fno-ident", "-mno-outline-atomics", "-c", HERE/"bridge.c", "-o", obj], check=True)
        subprocess.run([compiler / "ld.lld.exe", "-m", "aarch64elf", "-shared", "-soname", "wdbridge.so",
                        "-z", "defs", "-z", "relro", "-z", "now", "-z", "noexecstack", "-z",
                        "max-page-size=65536", "--strip-all", obj, *deps, "-o", output], check=True)
        return output.read_bytes()


def payload(files):
    out = io.BytesIO()
    catalog = []
    with zipfile.ZipFile(out, "w") as z:
        for name, data in sorted(files.items()):
            entry = zipfile.ZipInfo(name, (2026, 12, 12, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100444 << 16
            z.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
            mode = 400 if name.startswith("data/") else 500
            catalog.append(f'            "{sha(data)} {len(data)} {mode} {name}"')
    blob = out.getvalue()
    java = """package com.winlator.cmod;

/** Generated offline by tools/LiteXL/Build.py. Approved archive members only. */
final class DeskXLCatalog {
    private DeskXLCatalog() {}
    static final String ASSET="wdxl-runtime.zip";
    static final int LENGTH=%d;
    static final String SHA256="%s";
    static String[] items() {
        return new String[]{
%s
        };
    }
}
""" % (len(blob), sha(blob), ",\n".join(catalog))
    return blob, java.encode()


def check():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--include", type=Path, help="Alpine 3.21 aarch64 development headers")
    args = parser.parse_args()
    verifier = runpy.run_path(str(HERE.parent / "AssetPins.py"))
    verifier["check_file"](ASSET, verifier["load_pins"]()["assets/wdxl-runtime.zip"])
    with zipfile.ZipFile(ASSET) as z:
        files = {n: z.read(n) for n in z.namelist()}
        if len(files) != 66 or len(z.infolist()) != len(files):
            raise ValueError("Invalid input catalog")
    if sha(files[EMOJI]) != EMOJI_PIN or sha(files["lite-xl"]) != ORIGINAL:
        raise ValueError("Unexpected font or editor")
    if args.include:
        files[BRIDGE] = compile_bridge(files, args.include)
    files[PROFILE] = (HERE/"wd_entry.lua").read_bytes().replace(b"\r\n", b"\n")
    if payload(files) != (ASSET.read_bytes(), CATALOG.read_bytes().replace(b"\r\n", b"\n")):
        raise ValueError("Runtime or catalog mismatch")
    print(f"PASS {len(files)} files, runtime {sha(ASSET.read_bytes())}, bridge {sha(files[BRIDGE])}")


if __name__ == "__main__":
    check()

