"""Offline build, intentionally no calls into any other project's build script."""
from pathlib import Path
import os, hashlib, subprocess as sp

here = Path(__file__).resolve().parent
tmp = here.parents[2]/'work/linux-tools/xprobe'
tmp.mkdir(exist_ok=True,parents=True)
os.environ['TEMP'] = os.environ['TMP'] = str(tmp)
usr = here.parents[2]/'work/linux-tools/build/usr'
lib = usr/'lib'
tools = Path(os.environ['ANDROID_HOME'])/'ndk/28.0.13004108/toolchains/llvm/prebuilt/windows-x86_64/bin'
dst = tmp/'assets/linuxx11'
dst.mkdir(exist_ok=True,parents=True)
sha = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
for name,digest in {
    'crt1.o':'64fac5be47570c162f00b98f80b93de77bbf0dd5337e17d12c797e966325d894',
    'crti.o':'60c29c6c388cff74e82cedaa6bb86603fd80bee5de31f09efafade56e9fdb98d',
    'crtn.o':'6304b4a823a76328273ab3e4a1c1da2b4ed6a9ca8b10656761352db7a178f2f5',
    'libc.a':'dadb03db24c8adacbad7291709b12eeecb768750eb49e9bb07930d3fda4d6df1'
}.items():
    if sha(lib/name) != digest: raise ValueError('unverified musl library '+name)
obj=tmp/'mosaic.o'
sp.run([tools/'clang.exe','--target=aarch64-linux-musl','-std=c11','-Oz','-Wall','-Wextra',
        '-Werror','-nostdinc','-isystem',usr/'include','-ffunction-sections','-fdata-sections',
        '-fno-ident','-mno-outline-atomics','-c',here/'src/mosaic.c','-o',obj],check=True)
elf=tmp/'mosaic-arm64.bin'
sp.run([tools/'ld.lld.exe','-m','aarch64elf','-static','--gc-sections','--strip-all',
        '-z','noexecstack','-z','max-page-size=65536',lib/'crt1.o',lib/'crti.o',obj,
        lib/'libc.a',lib/'crtn.o','-o',elf],check=True)
(dst/elf.name).write_bytes(elf.read_bytes())
license_file=here.parents[2]/'WinXclipse-0.9.6/app/src/main/assets/linuxapps/musl-COPYRIGHT.txt'
(dst/license_file.name).write_bytes(license_file.read_bytes())
print(elf.name,elf.stat().st_size,sha(elf))
