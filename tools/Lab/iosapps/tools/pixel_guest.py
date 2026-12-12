"""Cross-link the same upstream resource reader for iOS and Apple Silicon macOS."""
from guests import root,work,ndk
import qoi_source,subprocess as sp

def build(out):
    qoi_source.check()
    out.mkdir(exist_ok=True,parents=True)
    src=root/'samples/pixel'
    libs={'/usr/lib/libSystem.B.dylib':'dyld_stub_binder _fopen _fseek _ftell _fread _fclose _malloc _free _memset',
          '/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics':'_CGDataProviderCreateWithData _CGColorSpaceCreateDeviceRGB _CGImageCreate _CGImageRelease _CGColorSpaceRelease _CGDataProviderRelease'}
    for name,target,platform,minimum in [('pixelios','arm64-apple-ios14.0','ios','14.0'),('pixelmac','arm64-apple-macos11.0','macos','11.0')]:
        stubs=[]
        for i,(lib,symbols) in enumerate(libs.items()):
            path=out/(name+str(i)+'.tbd')
            path.write_text(f"--- !tapi-tbd\ntbd-version: 4\ntargets: [ arm64-{platform} ]\ninstall-name: '{lib}'\nexports:\n  - targets: [ arm64-{platform} ]\n    symbols: [ {', '.join(symbols.split())} ]\n...\n",encoding='ascii',newline=chr(10))
            stubs.append(path)
        obj=out/(name+'.o')
        sp.run([ndk/'clang.exe','-target',target,'-ffreestanding','-nostdinc','-fno-stack-protector','-Oz','-fno-jump-tables','-mgeneral-regs-only','-I',src,'-I',qoi_source.folder,'-c',src/'pixel.c','-o',obj],check=True)
        sp.run([ndk/'ld.lld.exe','-flavor','darwin','-arch','arm64','-platform_version',platform,minimum,minimum,'-dead_strip','-no_uuid','-no_adhoc_codesign','-no_fixup_chains','-o',out/name,obj,*stubs],check=True)
        (out/(name+'.txt')).write_bytes(sp.check_output([ndk/'llvm-objdump.exe','--macho','-d','--indirect-symbols','--bind','--lazy-bind','--dylibs-used','--private-headers',name],cwd=out))
if __name__=='__main__':build(work/'v06')
