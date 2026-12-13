"""Offline rebuild/verification of eight Android/arm64 WinDeck components.

Uses a local NDK r27, CMake, Ninja and a pinned upstream SDL source archive.
All output goes to a fresh build tree. This tool never copies into stockLibs.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tarfile
import tempfile

ROOT=Path(__file__).resolve().parents[1]
APP=ROOT/'WinXclipse-0.9.6/app/src'
CPP=APP/'main/cpp'
INSTALLED=APP/'stockLibs/arm64-v8a'
REV='79de30a3455a815791ef9b008ecc6f05bd98aa9a'
URL='https://codeload.github.com/libsdl-org/SDL/tar.gz/'+REV
SDL_HASH='746368135416caa10b2cedc272cce7cd65d8ca93c3045f92326f50784ee5a9d2'
SDK='27.0.12077973'
APILEVEL=26
TARGETS=('winx_memory','winx_displayx_layer','winx_vulkan','patchelf','VkLayer_PerfCache','fakeinput','evshim','SDL2')
NAMES={'lib'+t+'.so' for t in TARGETS}
audit=runpy.run_path(str(ROOT/'tools/Audit-ElfPageSize.py'))['audit_elf']


def check(ok,detail):
    if not ok:
        raise ValueError(detail)


def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream,'sha256').hexdigest()


def sdl(archive,folder):
    check(sha(archive)==SDL_HASH,'Unexpected SDL source archive. Expected '+URL)
    folder.mkdir()
    with tarfile.open(archive,'r:gz') as reader:
        check(reader.pax_headers.get('comment')==REV,'Unexpected SDL revision')
        for entry in reader:
            parts=entry.name.split('/')
            check(parts[0]=='SDL-'+REV and all(p and p not in {'.','..'} and ':' not in p and '\\' not in p for p in parts),'Invalid archive path')
            if not entry.isfile():continue
            if parts[1] not in {'src','include','cmake','build-scripts','CMakeLists.txt','LICENSE.txt','sdl2.m4'} and not parts[1].endswith(('.in','.cmake')):continue
            dest=folder.joinpath(*parts[1:])
            dest.parent.mkdir(parents=True,exist_ok=True)
            with reader.extractfile(entry) as f,dest.open('xb') as out:
                shutil.copyfileobj(f,out)
    (folder/'REVISION.txt').write_text('release-2.32.0-204-g79de30a34\n',encoding='ascii',newline='\n')


def capture(tool,*args):
    return subprocess.check_output([str(tool),*args],encoding='utf8',errors='strict')


def symbols(reader,p):
    exports=[];required=set();weak=set()
    for row in capture(reader,'-W','--dyn-syms',p).splitlines():
        words=row.split()
        if len(words)<8 or not re.fullmatch('[0-9]+:',words[0]) or words[0]=='0:':continue
        _,_,size,kind,binding,visibility,group,name=words[:8]
        if group=='UND':
            (weak if binding=='WEAK' else required).add(name)
        else:
            # Code addresses and lengths may differ. Include storage sizes.
            exports.append((name,kind,binding,visibility,size if kind in ('OBJECT','TLS') else ''))
    return sorted(exports),sorted(required),sorted(weak)


def signature(entries):
    return hashlib.sha256(json.dumps(entries,separators=(',',':')).encode('utf8')).hexdigest()


def summary(reader,p):
    dyn=capture(reader,'-W','-d',p)
    exports,required,weak=symbols(reader,p)
    check(re.findall(r'\(SONAME\).*?\[([^]]+)\]',dyn)==[p.name],'Invalid SONAME '+p.name)
    check(not re.search(r'\((?:TEXTREL|RUNPATH|RPATH)\)',dyn),'Unexpected dynamic tags '+p.name)
    return dict(exports=len(exports),exportHash=signature(exports),required=required,weak=weak,
                needs=re.findall(r'\(NEEDED\).*?\[([^]]+)\]',dyn))


def inspect(reader,ndk,folder,reference):
    reports={};symbols_by_lib={}
    libs=ndk/'toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/lib/aarch64-linux-android'/str(APILEVEL)
    for name in sorted(NAMES):
        p=folder/name
        problems=audit(p)
        check(not problems,f'{name}: {problems}')
        obj=summary(reader,p)
        old=reference[name]
        for key in ('exports','exportHash','needs'):
            check(obj[key]==old[key],f'Interface change: {name} {key}')
        # Compare strong and optional imports independently. Optional symbols
        # must remain weak even when they are available on the test device.
        for key in ('required','weak'):
            check(signature(obj[key])==old[key+'Hash'],f'Import change: {name} {key}')
        found=set()
        for module in obj['needs']:
            if module not in symbols_by_lib:
                path=(folder if module in NAMES else libs)/module
                symbols_by_lib[module]={x[0].split('@')[0] for x in symbols(reader,path)[0]}
            found.update(symbols_by_lib[module])
        missing=set(x.split('@')[0] for x in obj['required'])-found
        check(not missing,f'{name} imports unavailable at API {APILEVEL}: {sorted(missing)}')
        program_headers=capture(reader,'-W','-l',p)
        check('GNU_RELRO' in program_headers and 'GNU_STACK' in program_headers and
              'BIND_NOW' in capture(reader,'-W','-d',p),'Missing linker protections on '+name)
        check(not any(line.lstrip().startswith('LOAD') and 'RWE' in line for line in program_headers.splitlines()),'Writable executable segment: '+name)
        reports[name]=dict(sha256=sha(p),size=p.stat().st_size,exports=obj['exports'],
                           imports=len(obj['required']),optional=obj['weak'],needed=obj['needs'])
    return reports

def cmake_tree(folder,ndk):
    # The original parent project redirects a few outputs to src. A small
    # independent parent keeps the same targets without writing into src.
    scope=(CPP/'CMakeLists.txt').read_text(encoding='utf8')
    cfg=scope[scope.index('add_library(VkLayer_PerfCache SHARED'):]
    cfg=re.sub(r'(?m)^ +perfcache/src/([\w.]+\.cpp)$',r'        "@DIR@/perfcache/src/\1"',cfg)
    cfg=cfg.replace('$'+'{CMAKE_CURRENT_SOURCE_DIR}/perfcache/include','"@DIR@/perfcache/include"')
    check(cfg.count('perfcache/src/')==9,'Unexpected performance cache build list')
    tree=r'''cmake_minimum_required(VERSION 3.22.1)
project(WinDeckArm64 LANGUAGES C CXX)
set(CMAKE_C_FLAGS "@CFLAGS@ -O2 -Wno-unused-function -Wimplicit-function-declaration")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Keep source locations stable in shader names, diagnostics and build IDs.
add_compile_options(-g0 "-ffile-prefix-map=@ROOT@=app" "-ffile-prefix-map=@HERE@=work" "-ffile-prefix-map=@NDK@=ndk")
add_link_options(-Wl,--no-undefined -Wl,-z,relro -Wl,-z,now -Wl,-z,noexecstack -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
add_library(winx_memory SHARED "@DIR@/winlator/guest_memory.c")
target_link_libraries(winx_memory log)
add_subdirectory("@DIR@/patchelf" patchelf)
add_subdirectory("@DIR@/winlator/renderer/displayx" displayx)
add_subdirectory("@DIR@/winlator/renderer/vulkan" vulkan)
add_library(fakeinput SHARED "@DIR@/winlator/fakeinput.cpp")
target_compile_options(fakeinput PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(fakeinput log dl)
''' + cfg + r'''
set(SDL_SHARED ON CACHE BOOL "" FORCE)
set(SDL_STATIC OFF CACHE BOOL "" FORCE)
set(SDL_TEST OFF CACHE BOOL "" FORCE)
set(SDL_TESTS OFF CACHE BOOL "" FORCE)
set(SDL2_DISABLE_INSTALL ON CACHE BOOL "" FORCE)
set(SDL2_DISABLE_SDL2MAIN ON CACHE BOOL "" FORCE)
add_subdirectory("@HERE@/SDL" sdl)
add_library(evshim SHARED "@DIR@/winlator/evshim.c")
target_include_directories(evshim PRIVATE "@HERE@/SDL/include")
target_link_libraries(evshim PRIVATE SDL2 log dl)
'''
    for name,path in (('HERE',folder),('NDK',ndk),('DIR',CPP),('ROOT',CPP)):
        tree=tree.replace('@'+name+'@',path.as_posix())
    tree=tree.replace('@CFLAGS@','$'+'{CMAKE_C_FLAGS}')
    (folder/'CMakeLists.txt').write_text(tree,encoding='utf8',newline='\n')


def build(out,archive,ndk,cm,ninja,jobs):
    sdl(archive,out/'SDL')
    cmake_tree(out,ndk)
    env=os.environ.copy()
    env['PATH']=str(cm.parent)+os.pathsep+env['PATH']
    env['SOURCE_DATE_EPOCH']='1704067200'
    def run(label,*args):
        log=out/(label+'.log')
        print(label,'in',out,flush=True)
        with log.open('wb') as fd:
            result=subprocess.run(args,stdout=fd,stderr=subprocess.STDOUT,env=env)
        check(result.returncode==0,'Build failed. See '+str(log))
    obj=out/'obj'
    run('configure',cm,'-G','Ninja','-S',out,'-B',obj,
        '-DCMAKE_MAKE_PROGRAM='+ninja.as_posix(),
        '-DCMAKE_TOOLCHAIN_FILE='+(ndk/'build/cmake/android.toolchain.cmake').as_posix(),
        '-DCMAKE_POLICY_VERSION_MINIMUM=3.5','-DCMAKE_BUILD_TYPE=',
        '-DANDROID_ABI=arm64-v8a','-DANDROID_PLATFORM=android-'+str(APILEVEL),
        '-DANDROID_STL=c++_static','-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON',
        '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON')
    run('compile',cm,'--build',obj,'--target',*TARGETS,'--parallel',str(jobs))
    lib=out/'libs'
    lib.mkdir()
    for name in sorted(NAMES):
        raw=list(obj.rglob(name))
        check(len(raw)==1,'Expected a single output for '+name)
        capture(ndk/'toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe',
                '--strip-unneeded','-o',lib/name,raw[0])
    return lib


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ndk',type=Path,default=Path(os.environ.get('ANDROID_HOME',''))/'ndk'/SDK)
    parser.add_argument('--cmake',type=Path,default=shutil.which('cmake') or 'C:/msys64/ucrt64/bin/cmake.exe')
    parser.add_argument('--ninja',type=Path,default=shutil.which('ninja') or 'C:/msys64/ucrt64/bin/ninja.exe')
    parser.add_argument('--jobs',type=int,choices=range(1,9),default=3)
    parser.add_argument('--sdl',type=Path,help='Local source archive from '+URL)
    parser.add_argument('--verify',type=Path,help='No build. Audit a stockLibs or rebuilt output directory.')
    parser.add_argument('--match',action='store_true',help='Require byte-identical hashes with NativeManifest.json')
    args=parser.parse_args()
    ndk=args.ndk.resolve()
    check('Pkg.Revision = '+SDK in (ndk/'source.properties').read_text(encoding='utf8').splitlines(),'Use Windows NDK '+SDK)
    reference=json.loads((ROOT/'tools/ComponentABI.json').read_text(encoding='utf8'))
    check(set(reference)==NAMES,'Unexpected ABI manifest')
    if not args.verify and not args.sdl:parser.error('Provide --sdl <tar.gz> or --verify <folder>')
    root=ROOT/'work'/'abi16'
    root.mkdir(parents=True,exist_ok=True)
    out=Path(tempfile.mkdtemp(prefix='r-',dir=root))
    binary=args.verify or build(out,args.sdl,ndk,args.cmake.resolve(),args.ninja.resolve(),args.jobs)
    reader=ndk/'toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe'
    report=inspect(reader,ndk,binary,reference)
    manifest=json.loads((ROOT/'tools/NativeManifest.json').read_text(encoding='utf8'))['stock']
    different=[k for k in sorted(report) if report[k]['sha256']!=manifest[k]]
    data=dict(ndk=SDK,api=APILEVEL,SDL=REV,sdlArchive=SDL_HASH,libraries=report,different=different)
    (out/'result.json').write_text(json.dumps(data,indent=2)+'\n',encoding='utf8',newline='\n')
    print('PASS',len(report),'libraries,',sum(v['exports'] for v in report.values()),'export signatures,',
          sum(v['imports'] for v in report.values()),'required imports. Receipt:',out/'result.json')
    if different:print('Binary differences:',', '.join(different))
    if args.match:check(not different,'Built binaries differ from NativeManifest.json')


if __name__=='__main__':
    main()
