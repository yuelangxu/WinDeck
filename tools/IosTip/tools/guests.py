"""Build local and pinned MIT sources against original text declarations."""
from pathlib import Path
import subprocess as sp,os,json
root=Path(__file__).resolve().parents[1]
work=root/'work'
work.mkdir(exist_ok=True)
os.environ.update(TMP=str(work),TEMP=str(work))
sdk=Path(os.environ['ANDROID_HOME'])
ndk=sdk/'ndk'/os.environ.get('WINDECK_NDK','28.0.13004108')/'toolchains/llvm/prebuilt/windows-x86_64/bin'
def build(out,paceOnly=False):
    out.mkdir(parents=True,exist_ok=True)
    names=json.loads((root/'samples/imports.json').read_text('utf-8'))
    def declarations(prefix):
        stubs=[]
        for i,(name,syms) in enumerate(names.items()):
            path=out/f'{prefix}-{i}.tbd'
            path.write_text(f"""--- !tapi-tbd
tbd-version: 4
targets: [ arm64-ios ]
install-name: '{name}'
exports:
  - targets: [ arm64-ios ]
    symbols: [ {', '.join(syms)} ]
...
""",encoding='ascii',newline=chr(10))
            stubs.append(path)
        return stubs
    common=declarations('declarations')
    for sample in ('answer.c','panel.m','clip.m','invalid.c','chroma.m','pace.m'):
        if paceOnly and sample!='pace.m': continue
        extra=[]
        if sample=='pace.m':
            extra=['-fno-zero-initialized-in-bss','-ffp-contract=off']
            for key,values in json.loads((root/'samples/pace-imports.json').read_text('utf8')).items():names.setdefault(key,[]).extend(values)
            stubs=declarations('pace')
        else:stubs=common
        base=Path(sample).stem
        obj=out/(base+'.o')
        sp.run([ndk/'clang.exe','-target','arm64-apple-ios10.0','-ffreestanding','-fno-stack-protector','-Os',*extra,'-c',root/'samples'/sample,'-o',obj],check=True)
        sp.run([ndk/'ld.lld.exe','-flavor','darwin','-arch','arm64','-platform_version','ios','10.0','10.0','-no_uuid','-o',out/base,obj]+(stubs if base!='answer' else []),check=True)
        dump=sp.check_output([ndk/'llvm-objdump.exe','--macho','-d','--indirect-symbols','--bind','--lazy-bind','--dylibs-used',base],cwd=out)
        (out/(base+'.txt')).write_bytes(dump)
def build_duet(out):
    import component
    component.check()
    out.mkdir(parents=True,exist_ok=True)
    src=component.folder/'UIColor+FlatColors'
    libs=json.loads((root/'samples/imports.json').read_text('utf8'))
    for key,values in json.loads((root/'samples/pace-imports.json').read_text('utf8')).items():
        if 'Foundation' not in key and 'QuartzCore' not in key:libs.setdefault(key,[]).extend(values)
    libs['/usr/lib/libSystem.B.dylib'].extend(['_dispatch_once','__NSConcreteGlobalBlock'])
    stubs=[]
    for i,(name,syms) in enumerate(libs.items()):
        path=out/f'duet-{i}.tbd'
        path.write_text(f"--- !tapi-tbd\ntbd-version: 4\ntargets: [ arm64-ios ]\ninstall-name: '{name}'\nexports:\n  - targets: [ arm64-ios ]\n    symbols: [ {', '.join(syms)} ]\n...\n",encoding='ascii',newline=chr(10))
        stubs.append(path)
    objects=[]
    for source in [root/'samples/duet.m',src/'UIColor+FlatColors.m']:
        obj=out/(source.stem+'.o')
        sp.run([ndk/'clang.exe','-target','arm64-apple-ios10.0','-ffreestanding','-fno-stack-protector','-Os','-fblocks','-fno-zero-initialized-in-bss','-ffp-contract=off','-fno-jump-tables','-I',root/'samples/include','-I',src,'-c',source,'-o',obj],check=True)
        objects.append(obj)
    sp.run([ndk/'ld.lld.exe','-flavor','darwin','-arch','arm64','-platform_version','ios','10.0','10.0','-no_uuid','-o',out/'duet',*objects,*stubs],check=True)
    dump=sp.check_output([ndk/'llvm-objdump.exe','--macho','-d','--indirect-symbols','--bind','--lazy-bind','--dylibs-used','duet'],cwd=out)
    (out/'duet.txt').write_bytes(dump)
    (out/'duet-meta.txt').write_bytes(sp.check_output([ndk/'llvm-objdump.exe','--macho','--objc-meta-data','duet'],cwd=out))
def build_controls(out):
    import rating
    rating.check()
    out.mkdir(parents=True,exist_ok=True)
    libs=json.loads((root/'samples/imports.json').read_text('utf8'))
    libs['/usr/lib/libobjc.A.dylib']+=['_objc_msgSendSuper2','_objc_alloc','__objc_empty_cache','_objc_setProperty_nonatomic']
    libs['/usr/lib/libSystem.B.dylib']+=['__NSConcreteStackBlock','__Block_object_assign','__Block_object_dispose']
    libs['/System/Library/Frameworks/Foundation.framework/Foundation']=['___CFConstantStringClassReference','_OBJC_METACLASS_$_NSObject']
    libs['/System/Library/Frameworks/UIKit.framework/UIKit']+=['_OBJC_CLASS_$_'+s for s in ['UIControl','UIView','UIWindow','UIImageView','UIImage']]+['_OBJC_METACLASS_$_UIControl','_UIGraphicsBeginImageContext','_UIGraphicsGetImageFromCurrentImageContext','_UIGraphicsEndImageContext']
    stubs=[]
    for i,(name,syms) in enumerate(libs.items()):
        path=out/f'control-{i}.tbd'
        path.write_text(f"--- !tapi-tbd\ntbd-version: 4\ntargets: [ arm64-ios ]\ninstall-name: '{name}'\nexports:\n  - targets: [ arm64-ios ]\n    symbols: [ {', '.join(syms)} ]\n...\n",encoding='ascii',newline=chr(10))
        stubs.append(path)
    for base in ('rating','meter','track'):
        objects=[]
        sources=[root/'samples/track.m'] if base=='track' else [root/'samples/rating.m',rating.folder/'TVStarRatingControl.m']
        for source in sources:
            obj=out/(base+'-'+source.stem+'.o')
            flags=['-fno-slp-vectorize'] if base=='track' else ['-DBLOCKS'] if base=='meter' and source.parent!=rating.folder else []
            sp.run([ndk/'clang.exe','-target','arm64-apple-ios10.0','-ffreestanding','-fno-stack-protector','-Os','-fblocks','-fno-zero-initialized-in-bss','-ffp-contract=off','-fno-jump-tables','-I',root/'samples/rating','-Wno-objc-property-no-attribute','-I',rating.folder,*flags,'-c',source,'-o',obj],check=True)
            objects.append(obj)
        sp.run([ndk/'ld.lld.exe','-flavor','darwin','-arch','arm64','-platform_version','ios','10.0','10.0','-no_uuid','-o',out/base,*objects,*stubs],check=True)
        dump=sp.check_output([ndk/'llvm-objdump.exe','--macho','-d','--indirect-symbols','--bind','--lazy-bind','--dylibs-used',base],cwd=out)
        (out/(base+'.txt')).write_bytes(dump)
if __name__=='__main__':build(work);build_duet(work);build_controls(work)
