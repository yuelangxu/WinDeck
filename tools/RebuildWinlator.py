"""py -3 tools/RebuildWinlator.py. Build only arm64 libwinlator.so under work/v12/native.
Requires Windows Python 3.9+, Android NDK 28, CMake >=3.22.1, Ninja, portable Khronos
OpenXR headers (MSYS2 mingw-w64-ucrt-x86_64-openxr-sdk), and original ARM64 libopenxr_loader.so.
Does not install, deploy or modify packaged libraries. Does not use host link libraries.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CPP = ROOT / 'WinXclipse-0.9.6/app/src/main/cpp'
STOCK = CPP.parents[1] / 'stockLibs/arm64-v8a'
WORK = ROOT / 'work/v12/native'
MSYS = Path(os.environ.get('MSYS2_UCRT64', 'toolchains/msys2/ucrt64'))
NDK = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or 'toolchains/android-sdk') / 'ndk/28.0.13004108'
AUDIT = runpy.run_path(str(ROOT/'tools/Audit-ElfPageSize.py'))['audit_elf']


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def target_source():
    """Keep source list, per-file flags, include paths and link list from the existing target."""
    original = (CPP/'CMakeLists.txt').read_text(encoding='utf-8')
    common = re.search(r'(?m)^set\(CMAKE_C_FLAGS .+\)$', original).group()
    target = re.search(r'(?ms)^add_library\(winlator SHARED.*?^target_link_libraries\(winlator\b.*?^\)', original).group()
    sources = re.findall(r'(?m)^\s*([\w./-]+\.(?:c|cpp))\s*$', target)
    require('winlator/drawable.c' in sources and 'xr/main.c' in sources, 'Unexpected winlator target')
    require('WXP_MEMSHIM_ENABLE_INTERPOSE_SYMBOLS=0' in target and 'WXP_RUNTIME_MONOLITHIC' in target,
            'Recheck memory shim and runtime mode before building')
    target = target.replace('$'+'{CMAKE_CURRENT_SOURCE_DIR}', CPP.as_posix())
    for source in sources:
        require((CPP/source).is_file(), 'Missing source: '+source)
        # Also rewrites set_source_files_properties on the memory shim.
        target = target.replace(source, '"'+(CPP/source).as_posix()+'"')
    cmake = f"""cmake_minimum_required(VERSION 3.22.1)
project(WinDeckNative LANGUAGES C CXX)
{common}
add_library(openxr_loader SHARED IMPORTED)
set_target_properties(openxr_loader PROPERTIES
  IMPORTED_LOCATION "{(STOCK/'libopenxr_loader.so').as_posix()}"
  INTERFACE_INCLUDE_DIRECTORIES "@INCLUDE_DIR@")
{target}
# The release build ID is computed before stripping. Exclude absolute
# checkout and temporary build paths from that ID and any __FILE__ values.
target_compile_options(winlator PRIVATE -g0
  "-ffile-prefix-map={CPP.as_posix()}=src" "-ffile-prefix-map={str(CPP).replace(chr(92), chr(92)*2)}=src"
  "-ffile-prefix-map=@INCLUDE-DIR-ROOT@=headers")
target_link_options(winlator PRIVATE -Wl,--no-undefined -Wl,-z,relro -Wl,-z,now
  -Wl,-z,noexecstack -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
"""
    return cmake, sources


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', type=Path, default=STOCK/'libwinlator.so',
                        help='Original libwinlator.so to compare against after updating the packaged copy')
    parser.add_argument('--check-only', action='store_true', help='Keep results only in a unique build directory')
    parser.add_argument('--ndk', type=Path, default=os.environ.get('ANDROID_NDK_HOME') or NDK)
    parser.add_argument('--openxr', type=Path, default=MSYS/'include/openxr',
                        help='Directory containing Khronos openxr.h and openxr_platform.h')
    parser.add_argument('--cmake', default=shutil.which('cmake') or str(MSYS/'bin/cmake.exe'))
    parser.add_argument('--ninja', default=shutil.which('ninja') or str(MSYS/'bin/ninja.exe'))
    parser.add_argument('--match',action='store_true',help='Require the exact packaged library SHA-256')
    args = parser.parse_args()
    ndk = args.ndk.resolve()
    version = (ndk/'source.properties').read_text(encoding='utf-8')
    require(re.search(r'Pkg\.Revision\s*=\s*28\.', version), 'NDK 28 required')
    tools = ndk/'toolchains/llvm/prebuilt/windows-x86_64/bin'
    stock = args.reference.resolve()
    xr = STOCK/'libopenxr_loader.so'
    require(stock.is_file() and xr.is_file() and not AUDIT(xr), 'Missing stock libraries or incompatible OpenXR loader')
    for header in ('openxr.h', 'openxr_platform.h', 'openxr_platform_defines.h'):
        require((args.openxr/header).is_file(), 'Missing Khronos header: '+header)
    cmake, sources = target_source()
    WORK.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix='build-', dir=WORK))
    env = dict(os.environ, TMP=str(out), TEMP=str(out), TMPDIR=str(out))
    env['PATH'] = str(Path(args.cmake).parent)+os.pathsep+env['PATH']
    print('Workspace:', out, 'Sources:', len(sources), flush=True)
    def run(*cmd):
        subprocess.run(cmd, cwd=out, env=env, check=True)
    def data(tool, *args):
        return subprocess.check_output([tools/(tool+'.exe'), *args], cwd=out, env=env, text=True)
    headers = out/'include/openxr'
    headers.mkdir(parents=True)
    for fp in args.openxr.glob('*.h'):
        shutil.copyfile(fp, headers/fp.name)
    (out/'CMakeLists.txt').write_text(cmake.replace('@INCLUDE_DIR@',headers.parent.as_posix()).replace('@INCLUDE-DIR-ROOT@',out.as_posix()), encoding='utf-8')
    run(args.cmake, '-S', '.', '-B', 'obj', '-G', 'Ninja', '-DCMAKE_MAKE_PROGRAM='+Path(args.ninja).as_posix(),
        '-DCMAKE_TOOLCHAIN_FILE='+(ndk/'build/cmake/android.toolchain.cmake').as_posix(),
        '-DCMAKE_POLICY_VERSION_MINIMUM=3.5', '-DCMAKE_BUILD_TYPE=Release',
        '-DANDROID_ABI=arm64-v8a', '-DANDROID_PLATFORM=android-26', '-DANDROID_STL=c++_static',
        '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON', '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON')
    run(args.cmake, '--build', 'obj', '--target', 'winlator', '--parallel', '3')
    new = out/'libwinlator.so'
    run(tools/'llvm-strip.exe', '--strip-unneeded', '-o',new, out/'obj/libwinlator.so')
    def inspect(path):
        dynamic = data('llvm-readelf', '-dW', path)
        symbols = {line.split()[-1]:line.split()[-2] for line in
                   data('llvm-nm','-D','--defined-only',path).splitlines() if line.strip()}
        required = re.findall(r'\(NEEDED\).*?\[([^]]+)\]', dynamic)
        soname = re.search(r'\(SONAME\).*?\[([^]]+)\]', dynamic).group(1)
        require(soname=='libwinlator.so' and '(TEXTREL)' not in dynamic and 'RUNPATH' not in dynamic, 'Invalid dynamic section')
        return symbols, required
    old, old_needed = inspect(stock)
    symbols, needed = inspect(new)
    jni = sorted(s for s in symbols if s.startswith('Java_'))
    missing = sorted(old.keys()-symbols.keys())
    public_missing = [s for s in missing if not s.startswith('_Z')]
    strong_missing = [s for s in missing if old[s] != 'W']
    # NDK/optimizer changes may inline previously exported weak C++ templates.
    # Even a weak symbol must stay available if another packaged library imports it.
    imported_missing = {}
    peers = sorted(path for path in STOCK.glob('*.so') if path.name != 'libwinlator.so')
    for peer in peers:
        refs = {line.split()[-1].split('@')[0] for line in
                data('llvm-nm','-D','--undefined-only',peer).splitlines() if line.strip()}
        if refs.intersection(missing):
            imported_missing[peer.name] = sorted(refs.intersection(missing))
    result = dict(stock_sha256=sha(stock), sha256=sha(new), bytes=new.stat().st_size,
                  ndk=version.strip(), source_count=len(sources), source_sha256={f:sha(CPP/f) for f in sources},
                  openxr_loader_sha256=sha(xr), header_sha256={f.name:sha(f) for f in headers.glob('*.h')},
                  old_needed=old_needed, needed=needed, stock_exports=len(old), exports=len(symbols),
                  jni=jni, missing_exports=missing, added_exports=sorted(symbols.keys()-old.keys()),
                  checked_peers=[p.name for p in peers], imported_missing=imported_missing,
                  missing_strong_exports=strong_missing,
                  missing_c_exports=public_missing, elf_errors=AUDIT(new),
                  segments=data('llvm-readelf','-lW',new).splitlines())
    report = out/'audit.json'
    report.write_text(json.dumps(result, indent=2), encoding='utf-8')
    print('Audit:',report,'Stock/new exports:',len(old),len(symbols),'JNI:',len(jni),'Missing C:',public_missing)
    require(not result['elf_errors'], 'ELF alignment or NX check failed')
    require(not (public_missing or strong_missing or imported_missing) and old_needed==needed,
            'Review missing exports or changed libraries')
    require(len([s for s in jni if s.startswith('Java_com_winlator_XrActivity_')])==8, 'XR exports missing')
    if args.match:
        require(sha(new)==sha(STOCK/new.name), 'Rebuilt libwinlator differs from the packaged library')
    if args.check_only:
        print('Verified isolated output:', new, result['sha256'])
        return
    for name in ('libwinlator.so','audit.json'):
        shutil.copyfile(out/name, WORK/(name+'.tmp'))
        (WORK/(name+'.tmp')).replace(WORK/name)
    print('Verified isolated output:', WORK/new.name, result['sha256'])


if __name__ == '__main__':
    main()
