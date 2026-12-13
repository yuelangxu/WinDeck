"""Reproduce the Linux/ARM64 touch profiles. No APK scripts, signing or deployment.
Only first-party code is linked. The Alpine app and data stay in their archives.
"""
import os,sys,io,subprocess as sp,hashlib,zlib,tarfile,shutil,json,re
from pathlib import Path,PurePosixPath
ROOT=Path(__file__).resolve().parent
W=ROOT/"work"
TEMP=W/"tmp"
W.mkdir(exist_ok=True)
TEMP.mkdir(exist_ok=True)
os.environ["TEMP"]=os.environ["TMP"]=os.environ["TMPDIR"]=str(TEMP)
TC=(Path(os.environ["ANDROID_HOME"])/"ndk/28.0.13004108/toolchains/llvm/prebuilt/windows-x86_64/bin" if os.environ.get("ANDROID_HOME") else None)
MAIN=ROOT/"app/src/main"
ASSETS=MAIN/"assets"
JAVA=MAIN/"java/com/winlator/cmod"
CDN="https://dl-cdn.alpinelinux.org/alpine/v3.21/"
KEY="alpine-devel@lists.alpinelinux.org-616ae350.rsa.pub"
PUB="d11f6b21c61b4274e182eb888883a8ba8acdbf820dcc7a6d82a7d9fc2fd2836d"
LOCK="11cbb272a32fba471007a17e61cdef853f6dff33c8196069b5f7b3c74174ca59"
GAME="b21f8bcf66b4419b510f2738edf3b29e905281eec955760123df28e58afe5c73"
LIBS="""libSDL2-2.0.so.0 libSDL2_image-2.0.so.0 libSDL2_mixer-2.0.so.0 libSDL2_ttf-2.0.so.0
libintl.so.8 libgcc_s.so.1 libstdc++.so.6 libfreetype.so.6 libharfbuzz.so.0 libpng16.so.16
libz.so.1 libpcre2-8.so.0 libgraphite2.so.3 libglib-2.0.so.0 libbz2.so.1
libbrotlidec.so.1 libbrotlicommon.so.1""".split()
SHARED={"musl","sdl2","freetype","pcre2","libpng","zlib","libbz2","brotli-libs"}
def check(b,why):
    if not b:raise ValueError(why)
def sha(b):return hashlib.sha256(b).hexdigest()
def put(p,data):
    check(p.resolve().is_relative_to(ROOT) and p.resolve()==p.absolute() and not p.is_symlink(),"write outside touch")
    if isinstance(data,str):data=data.encode()
    p.parent.mkdir(exist_ok=True,parents=True)
    if not p.exists() or p.read_bytes()!=data:p.write_bytes(data)
def get(url,name,pin):
    check(name==Path(name).name and url.startswith("https://"),"source")
    cache=W/"downloads"/name
    for parent in (ROOT/"input",W/"downloads",ROOT.parent/"download",ROOT.parents[1]/"stock/download"):
        p=parent/name
        if p.is_file():
            check(sha(p.read_bytes())==pin,"digest "+name)
            return p
    check("--fetch" in sys.argv,"missing "+name+" use --fetch for pinned developer inputs")
    part=TEMP/(name+".part")
    sp.run(["curl.exe","-q","-fsSL","--proto","=https","--proto-redir","=https",
        "--max-time","60","--retry","1","--max-filesize","25165824",url,"-o",part],check=True)
    check(sha(part.read_bytes())==pin,"download "+name)
    put(cache,part.read_bytes())
    return cache
def member(b,limit):
    g=zlib.decompressobj(31)
    v=g.decompress(b,limit)
    check(g.eof and len(v)<limit,"oversize gzip")
    return tarfile.open(fileobj=io.BytesIO(v),mode="r:"),g.unused_data,len(v)
def approved(b,key,row):
    sig,signed,_=member(b,1<<20)
    ctl,compressed,_=member(signed,1<<20)
    signature=TEMP/"alpine.sig"
    put(signature,sig.extractfile(".SIGN.RSA."+KEY).read())
    openssl=shutil.which("openssl.exe") or "C:/Program Files/Git/usr/bin/openssl.exe"
    sp.run([openssl,"dgst","-sha1","-verify",key,"-signature",signature],
           input=signed[:-len(compressed)],check=True,stdout=sp.PIPE)
    meta=ctl.extractfile(".PKGINFO").read().decode().splitlines()
    for k,v in (("pkgname",row["name"]),("pkgver",row["version"]),("datahash",sha(compressed)),
                ("arch","noarch" if row["name"]=="lbreakouthd-data" else "aarch64")):
        check(k+" = "+v in meta,"signed "+k)
    ar,tail,n=member(compressed,(48 if row["name"].endswith("-dev") else 8)<<20)
    check(not tail,"trailing data")
    return ar,len(b)-len(compressed),n
def elf(b):
    check(TC is not None,"set ANDROID_HOME for the compiler")
    check(b[:7]==b"\x7fELF\x02\x01\x01" and b[18:20]==b"\xb7\x00","ELF")
    text=sp.check_output([TC/"llvm-readelf.exe","-d","-"],input=b).decode()
    check("TEXTREL" not in text and "RPATH" not in text and "RUNPATH" not in text,"dynamic flags")
    return sorted(re.findall(r"NEEDED\).*?\[(.*?)\]",text))
def runtime_file(path):
    # This compact profile exposes the upstream original level set only.
    return not path.startswith("usr/share/lbreakouthd/levels/") or path.endswith("/LBreakoutHD")
def manifest():
    raw=(ROOT/"input/alpine.json").read_bytes()
    check(sha(raw)==LOCK,"package lock")
    key=get("https://alpinelinux.org/keys/"+KEY,"alpine.pub",PUB)
    entries={};packages=[];deps={}
    for row in json.loads(raw):
        name=row["name"];url=row["url"]
        check(url.startswith(CDN),"fixed repo")
        tail=url[len(CDN):]
        path=get(url,tail.split("/")[-1],row["sha256"])
        b=path.read_bytes()
        ar,skip,n=approved(b,key,row)
        pkg=dict(**row,bytes=len(b),skip=skip,raw=n,files=[])
        for m in ar:
            if not m.isfile():continue
            src=m.name
            check(re.fullmatch(r"[A-Za-z0-9_\-+/.]+",src) and ".." not in PurePosixPath(src).parts and not src.startswith("/"),"member "+src)
            if name.endswith("-dev"):
                if (src.startswith("usr/include/") and src.endswith(".h")) or src in ("usr/lib/Scrt1.o","usr/lib/crti.o","usr/lib/crtn.o"):
                    put(W/"sys"/src,ar.extractfile(m).read())
                continue
            dest=""
            if name=="musl" and src=="lib/ld-musl-aarch64.so.1":dest=Path(src).name
            elif name=="lbreakouthd" and src=="usr/bin/lbreakouthd":dest=name
            elif name=="lbreakouthd-data" and src.startswith("usr/share/lbreakouthd/"):dest=src
            else:
                match=[v for v in LIBS if Path(src).name==v or Path(src).name.startswith(v+".")]
                if len(match)==1:dest="lib/"+match[0]
            if not dest:continue
            data=ar.extractfile(m).read()
            check(dest not in entries and 0<len(data)<4<<20 and len(data)==m.size,"file "+dest)
            if not dest.startswith("usr/"):deps[dest]=elf(data)
            if dest=="lbreakouthd":check(sha(data)==GAME,"app")
            if name in ("musl","sdl2"):put(W/"link"/dest,data)
            item=dict(path=dest,sha256=sha(data),size=m.size,offset=m.offset_data,source=src)
            entries[dest]=item
            pkg["files"].append(item)
        if name.endswith("-dev"):continue
        check(pkg["files"],"no runtime files "+name)
        pkg["shared"]=name in SHARED
        packages.append(pkg)
    enabled={"lbreakouthd"}
    while True:
        needed=set("lib/"+d for n in enabled for d in deps[n] if d!="libc.musl-aarch64.so.1")
        if not needed-enabled:break
        enabled.update(needed)
    check(needed==set("lib/"+n for n in LIBS),"unexpected closure "+str(needed.symmetric_difference(set("lib/"+n for n in LIBS))))
    check(len(entries)==213,"expected 213 fixed files, saw "+str(len(entries)))
    put(W/"approved.json",json.dumps(packages,indent=2)+"\n")
    put(ROOT/"evidence/needed.json",json.dumps(deps,indent=2)+"\n")
    print("Verified 21 Alpine RSA envelopes, SHA-256, arch and signed payloads. Shared",sum(len(p["files"]) for p in packages if p["shared"]),
          "new APK archives",sum(not p["shared"] for p in packages),"network bytes",sum(p["bytes"] for p in packages if not p["shared"]))
    return packages
def build(source,name,pie=False):
    check(TC is not None,"set ANDROID_HOME for the compiler")
    inc=W/"sys/usr/include"
    obj=W/(source+".o")
    target=W/name
    sp.run([TC/"clang.exe","--target=aarch64-linux-musl","-std=c11","-Os","-DNDEBUG","-Wall","-Wextra","-Werror",
        "-DSDL_DISABLE_ARM_NEON_H","-fPIC","-nostdinc","-isystem",inc,"-isystem",inc/"SDL2","-fno-ident",
        "-mno-outline-atomics","-c",ROOT/"src"/(source+".c"),"-o",obj],check=True)
    lib=W/"sys/usr/lib"
    flags=["-pie","--dynamic-linker","/lib/ld-musl-aarch64.so.1",lib/"Scrt1.o",lib/"crti.o"] if pie else ["-shared","-soname",name]
    sp.run([TC/"ld.lld.exe","-m","aarch64elf",*flags,"-z","defs","-z","relro","-z","now",
        "-z","noexecstack","-z","max-page-size=65536","--strip-all",obj,W/"link/lib/libSDL2-2.0.so.0",
        W/"link/ld-musl-aarch64.so.1",*([lib/"crtn.o"] if pie else []),"-o",target],check=True)
    data=target.read_bytes()
    check(elf(data)==["libSDL2-2.0.so.0","libc.musl-aarch64.so.1"],"unexpected dependencies")
    print("Built",source,len(data),sha(data))
    return data
if __name__=="__main__":
    if "--compile" not in sys.argv:manifest()
    build("deskpipe","deskpipe.so")
