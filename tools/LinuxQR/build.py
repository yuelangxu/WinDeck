"""Build against the pinned Alpine musl sysroot. No Android/bionic CRT is linked."""
from pathlib import Path
import hashlib, os, subprocess as sp, tarfile, zlib, io, shutil
here = Path(__file__).resolve().parent
cache = here.parents[1] / "work/linux-tools/cache"
build = here.parents[1] / "work/linux-tools/build"
bin = Path(os.environ["ANDROID_HOME"]) / "ndk/28.0.13004108/toolchains/llvm/prebuilt/windows-x86_64/bin"
for p in (cache,build): p.mkdir(exist_ok=True,parents=True)
os.environ["TEMP"] = os.environ["TMP"] = str(build)
sha = lambda b: hashlib.sha256(b).hexdigest()
def fetch(name,url,digest):
    dst=cache/name
    if not dst.exists():
        temp=cache/(name+".download")
        sp.run(["curl.exe","-fsSL","--max-time","60","--retry","2",url,"-o",temp],check=True)
        if sha(temp.read_bytes()) != digest: raise ValueError("Unexpected download "+name)
        temp.replace(dst)
    if sha(dst.read_bytes()) != digest: raise ValueError("Bad digest "+name)
    print("verified", name, digest)
    return dst
def unpack(apk):
    key=fetch("alpine.pub","https://alpinelinux.org/keys/alpine-devel@lists.alpinelinux.org-616ae350.rsa.pub","d11f6b21c61b4274e182eb888883a8ba8acdbf820dcc7a6d82a7d9fc2fd2836d")
    def split(b):
        d=zlib.decompressobj(31)
        content=d.decompress(b)
        if not d.eof: raise ValueError("Truncated APK")
        return tarfile.open(fileobj=io.BytesIO(content),mode="r:"),d.unused_data
    sig,body=split(apk.read_bytes())
    ctrl,data=split(body)
    signature=build/"signature"
    signature.write_bytes(sig.extractfile(".SIGN.RSA.alpine-devel@lists.alpinelinux.org-616ae350.rsa.pub").read())
    openssl=shutil.which("openssl.exe") or "C:/Program Files/Git/usr/bin/openssl.exe"
    sp.run([openssl,"dgst","-sha1","-verify",key,"-signature",signature],input=body[:len(body)-len(data)],check=True)
    meta=ctrl.extractfile(".PKGINFO").read().decode().splitlines()
    if "datahash = "+sha(data) not in meta or "arch = aarch64" not in meta: raise ValueError("Bad APK data")
    print("signed data",sha(data))
    return tarfile.open(fileobj=io.BytesIO(data),mode="r:gz")
def main():
    upstream="https://raw.githubusercontent.com/nayuki/QR-Code-generator/v1.8.0/c/"
    c=fetch("qrcodegen.c",upstream+"qrcodegen.c","300eff07ee25baaa7578f20284411638154716379437391e7e689c0e6ce81403")
    fetch("qrcodegen.h",upstream+"qrcodegen.h","e82df4bff37d18b5863b9e7486fe6bda1b6cda8c3b9ecebfec473907265cb589")
    dev=unpack(fetch("musl-dev.apk","https://dl-cdn.alpinelinux.org/alpine/v3.22/main/aarch64/musl-dev-1.2.5-r13.apk","9d100736f645f15c01da723c9bafd8a843ae847ef4334aa4c0f53405dcfa4dff"))
    libs=build/"usr/lib"
    for e in dev:
        if e.isfile() and (e.name.startswith("usr/include/") or e.name in ("usr/lib/libc.a","usr/lib/crt1.o","usr/lib/crti.o","usr/lib/crtn.o")):
            target=(build/e.name).resolve()
            if not target.is_relative_to(build): raise ValueError("Invalid build path")
            target.parent.mkdir(parents=True,exist_ok=True)
            target.write_bytes(dev.extractfile(e).read())
    obj=[]
    for src in (here/"src/wdqr.c",c):
        obj.append(build/(src.stem+".o"))
        sp.run([bin/"clang.exe","--target=aarch64-linux-musl","-std=c11","-Oz","-DNDEBUG","-Wall","-Wextra","-Werror","-nostdinc","-isystem",build/"usr/include","-I",cache,"-ffunction-sections","-fdata-sections","-fno-ident","-mno-outline-atomics","-c",src,"-o",obj[-1]],check=True)
    elf=build/"wdqr-arm64.bin"
    sp.run([bin/"ld.lld.exe","-m","aarch64elf","-static","--gc-sections","--strip-all","-z","noexecstack","-z","max-page-size=65536",libs/"crt1.o",libs/"crti.o",*obj,libs/"libc.a",libs/"crtn.o","-o",elf],check=True)
    print("built",elf.stat().st_size,sha(elf.read_bytes()))
if __name__=="__main__": main()
