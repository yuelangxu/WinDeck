"""Rebuild WinDeck's guest examples offline and verify shipped bytes without replacing them."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "tools/Lab"
ASSETS = ROOT / "WinXclipse-0.9.6/app/src/main/assets/desktop/lab"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require_hash(path, expected):
    actual = digest(path)
    if actual != expected:
        raise SystemExit(f"SHA-256 mismatch for {path.name}, expected {expected}, got {actual}")
    print(f"{path.name} {actual} verified")


def compare(staged, asset):
    if staged.read_bytes() != asset.read_bytes():
        raise SystemExit(f"Rebuild mismatch for {asset.name}, shipped {digest(asset)}, rebuilt {digest(staged)}")
    print(f"{staged.name} {digest(staged)} identical")


def verify_apk(path):
    prefix = "assets/desktop/lab/"
    expected = {prefix + f.relative_to(ASSETS).as_posix(): f for f in ASSETS.rglob("*") if f.is_file()}
    with ZipFile(path) as apk:
        entries = [f for f in apk.infolist() if f.filename.startswith(prefix) and not f.is_dir()]
        names = {f.filename for f in entries}
        if len(names) != len(entries) or names != set(expected):
            raise SystemExit(f"APK lab inventory mismatch or duplicate entry, differing paths {sorted(names ^ set(expected))}")
        for entry in entries:
            local = expected[entry.filename]
            if entry.file_size != local.stat().st_size or apk.read(entry) != local.read_bytes():
                raise SystemExit(f"APK lab byte mismatch for {entry.filename}")
    print(f"PASS {len(entries)} APK lab assets byte-identical to source", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work-dir", type=Path, default=ROOT / "work/guest-lab",
                        help="Output directory for unwrapped test apps and temporary objects")
    parser.add_argument("--apk", type=Path, help="Verify packaged guest assets in this WinDeck APK")
    options = parser.parse_args()
    if options.apk:
        verify_apk(options.apk)
    work = options.work_dir.resolve()
    if work == ASSETS.resolve() or ASSETS.resolve() in work.parents:
        raise SystemExit("Use a work directory outside the packaged assets")
    work.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, TMP=str(work), TEMP=str(work))
    llvm = (Path(env["ANDROID_HOME"]) / "ndk" / env.get("WINDECK_NDK", "28.0.13004108")
            / "toolchains/llvm/prebuilt/windows-x86_64/bin")

    def run(cmd, *args):
        subprocess.run([llvm / (cmd + ".exe"), *args], check=True, cwd=work, env=env)

    # Original upstream test programs are fixed inputs. They are never run or relinked here.
    for name, expected in {
        "go-hello.bin": "5e263e9e4a5898044147825eb1862317d60519f6dcfa847630fee898117d85ee",
        "hello-macos.bin": "513fc05171c374c1308d93049b6591ae28eb0cacdb23c1c9599ef55a3a87cea7",
        "llvm-hello.bin": "28fdcea259580f880bc6e0d6b263ffaea2a6ff74735d6b9f361ee87f283e6059",
        "llvm-global.bin": "e70e2a0b2235f3f8931c47ccbc2126419747493f8373d8162de1f2175e49dc02",
        "LLVM-LICENSE.txt": "8d85c1057d742e597985c7d4e6320b015a9139385cff4cbae06ffc0ebe89afee",
        "Go-LICENSE.txt": "911f8f5782931320f5b8d1160a76365b83aea6447ee6c04fa6d5591467db9dad",
        "MarketKernel-LICENSE.txt": "6340433613197bab9d5298318a673638e16e537e29ea9780133b8a72087f434e",
        "colrm-NOTICE.txt": "7dff6e1cf48ad62e530c9b79959b736563b7554f8fe36984e256a6748737bdfa",
        "xv6-LICENSE.txt": "677302f30c9882c1f81b9be8ceda6efd4edff5576b9e02963b6114cf70c3162c",
        "FlatColors-LICENSE.txt": "aee9cec03b865ff7880dffb41725cd61e39da981041fc198a7844d4ffceb018d",
        "text_cmds-LICENSE.txt": "b5c8222acb4fc87a0d6c598c2911e5aa5939615db587c3018211bd07e8412b57",
        "NetBSD-NOTICE.txt": "a0cec4086aec8a903c0025f5112d0416a89dbd6b302ec188be7ce81e4cf8e89b",
    }.items():
        require_hash(ASSETS / name, expected)
    for name, expected in {
        "expand.c": "544255c746d6bae85ceb50a094c3d1262ce493931a56bb679e36660decee4403",
        "unexpand.c": "d4733100e45b33be037a0bf43bf0a17e738a59178074a6b9b6fd605042b0c8f6",
        "bsd-echo.c": "06d241a7305b4631b5154fe2ba72b433199e945f573dea46b9b0f17a4eeaed04",
        "bsd-colrm.c": "a50694d99605ef7fc49ebfee2fb234e8e164fa66f6f7a81b7f8243b02c59705d",
        "xv6-cat.c": "44b0acf6d999a9addc466faa090c8349962a7a51528c8af2e7afae4bf2437df0",
        "xv6-wc.c": "89bdbe572fda16deee86b94365754db4e9834f50c7067a8aedac1b5a89edd769",
    }.items():
        require_hash(SRC / "mac" / name, expected)

    def ios_stubs(prefix, imports):
        stubs = []
        for n, (lib, symbols) in enumerate(imports.items()):
            path = work / f"{prefix}-{n}.tbd"
            path.write_text(f"""--- !tapi-tbd
tbd-version: 4
targets: [ arm64-ios ]
install-name: '{lib}'
exports:
  - targets: [ arm64-ios ]
    symbols: [ {', '.join(symbols)} ]
...
""", encoding="ascii", newline="\n")
            stubs.append(path)
        return stubs

    imports = json.loads((SRC / "ios/imports.json").read_text(encoding="utf-8-sig"))
    shared_stubs = ios_stubs("declarations", imports)
    extras = json.loads((SRC / "ios/pace-imports.json").read_text(encoding="utf-8-sig"))

    def extended_stubs(name):
        combined = {lib: list(symbols) for lib, symbols in imports.items()}
        for lib, symbols in extras.items():
            if name == "duet" and ("Foundation" in lib or "QuartzCore" in lib):
                continue
            combined.setdefault(lib, []).extend(symbols)
        if name == "duet":
            combined["/usr/lib/libSystem.B.dylib"].extend(["_dispatch_once", "__NSConcreteGlobalBlock"])
        return ios_stubs(name, combined)

    flat = SRC / "ios/flatcolors/UIColor+FlatColors"
    require_hash(flat / "UIColor+FlatColors.h", "2b40b80523406cd9448065fe7864c05255c5b9f9767e3c72b7edf4c770f3c1dd")
    require_hash(flat / "UIColor+FlatColors.m", "9bd75f35297683dc2987067f8b42ecc87e99caadb906cebf8eac5cc3484bf330")
    for name in ("panel", "clip", "chroma", "pace", "duet"):
        sources = [SRC / "ios" / (name + ".m")]
        extra = []
        stubs = shared_stubs
        if name in ("pace", "duet"):
            extra = ["-fno-zero-initialized-in-bss", "-ffp-contract=off"]
            stubs = extended_stubs(name)
        if name == "duet":
            sources.append(flat / "UIColor+FlatColors.m")
            extra = ["-fblocks", *extra, "-fno-jump-tables", "-I", SRC / "ios/include", "-I", flat]
        objects = []
        for src in sources:
            obj = src.stem + ".o"
            run("clang", "-target", "arm64-apple-ios10.0", "-ffreestanding", "-fno-stack-protector",
                "-Os", *extra, "-c", src, "-o", obj)
            objects.append(obj)
        run("ld.lld", "-flavor", "darwin", "-arch", "arm64", "-platform_version", "ios", "10.0", "10.0",
            "-no_uuid", "-o", name, *objects, *stubs)
        compare(work / name, ASSETS / (name + ".bin"))

    # TabKit embeds the two filters with its own in-memory IO. Keep the CLI sources untouched.
    embedded = {}
    for tool, stop in (("expand", "exit(rval);"), ("unexpand", "exit(failed != 0);")):
        source = (SRC / "mac" / (tool + ".c")).read_bytes()
        if source.count(stop.encode()) != 1:
            raise SystemExit(f"Unexpected normal exit in {tool}")
        unit = work / ("embedded-" + tool + ".c")
        unit.write_bytes(source.replace(stop.encode(), stop.replace("exit(", "return (").encode()))
        embedded[tool] = unit

    apps = ("Confirm", "TextStats", "Tally", "PocketNotes", "TabKit")
    for name in (*apps, "rotate", "bsd-echo", "bsd-colrm", "xv6-cat", "xv6-wc", "expand", "unexpand"):
        app = name in apps
        stem = "notes" if name == "PocketNotes" else name.lower()
        mixed_bindings = app and name != "Confirm"
        src = SRC / "mac" / (stem + (".m" if app else ".c"))
        libs = ["System"]
        if app:
            libs.extend(("objc", "AppKit", "Foundation"))
        if mixed_bindings:
            libs.append("CoreFoundation")
        slices = []
        for arch in ("arm64", "x86_64"):
            obj = stem + "-" + arch
            # Mirror the fixture linker options to exercise both dyld binding formats.
            classic = mixed_bindings and arch == "x86_64"
            thin = obj + ("-classic" if classic else "")
            flags = ["-target", arch + "-apple-macos13", "-Oz", "-I", SRC / "mac/include",
                     "-ffreestanding", "-fno-stack-protector", "-fno-unwind-tables"]
            objects = [obj + ".o"]
            run("clang", *flags, "-c", src, "-o", objects[0])
            if name == "TabKit":
                for tool, unit in embedded.items():
                    part = unit.stem + "-" + arch + ".o"
                    run("clang", *flags, "-Dmain=filter_" + tool, "-Dgetwchar=tab_get", "-Dputwchar=tab_put",
                        "-Dgetopt=tab_getopt", "-Doptind=tab_optind", "-Doptarg=tab_optarg", "-c", unit, "-o", part)
                    objects.append(part)
            run("ld.lld", "-flavor", "darwin", "-arch", arch, "-platform_version", "macos", "13.0", "13.0",
                "-no_fixup_chains" if classic else "-fixup_chains", "-e", "_main", "-o", thin, *objects,
                *(SRC / "mac" / (lib + ".tbd") for lib in libs))
            slices.append(thin)
        relative = Path(name)
        if app:
            contents = Path(name + ".app/Contents")
            relative = contents / "MacOS" / name
            (work / relative.parent).mkdir(parents=True, exist_ok=True)
            plist = contents / "Info.plist"
            expected = {
                "Confirm": "3d4f1e42b621dd3525179e7094191fa9a4f88a3b6a51fd499e978c0d45232217",
                "TextStats": "f0f98b389e973bfd8787abcb0aba982586a06f1398c5c6c34b9290cb51340bc5",
                "Tally": "06a60f1404c1d1689c630535cc13b26569eddc703c948856d317e58c898d4999",
                "TabKit": "e629810f07bd3a281d604ea25805f0a8d83168d68e1dd3ff2d2d610824bd738a",
                "PocketNotes": "e1093faea9d55f6da756b8a7b1cca3346799a02f8c3b5e35a438c166c7f34a32",
            }[name]
            require_hash(ASSETS / plist, expected)
            shutil.copyfile(ASSETS / plist, work / plist)
        run("llvm-lipo", "-create", *slices, "-output", work / relative)
        compare(work / relative, ASSETS / relative.with_suffix(".bin"))



if __name__ == "__main__":
    main()
