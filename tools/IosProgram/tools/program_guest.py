# SPDX-License-Identifier: MIT
"""Pinned Objective-C guest. No SDK, code-signing, framework implementation or native execution."""
# WinDeck mainline sets its own build directory. Original guest code and tool flags are unchanged.
from pathlib import Path
import os
root=Path(__file__).resolve().parents[1]
work=root.parents[1]/'work/ios-rebuild'
ndk=Path(os.environ['ANDROID_HOME'])/'ndk'/os.environ.get('WINDECK_NDK','28.0.13004108')/'toolchains/llvm/prebuilt/windows-x86_64/bin'
work.mkdir(exist_ok=True,parents=True)
os.environ.update(TMP=str(work),TEMP=str(work))
import json,hashlib,subprocess as sp,plistlib,zipfile
NAME='HydrateMate'
DEPLOY='13.0'
FOLDER=root/'third_party/hydrate'
HEADERS=root/'samples/program'
PIN='1230adec958fd970eebc57846f6f2b7e3231c7bcd4aba2478f598ba5e9c1865b'
def sha(b):return hashlib.sha256(b).hexdigest()
def verify():
    raw=(FOLDER/'source.json').read_bytes()
    if sha(raw)!=PIN:raise ValueError('source index')
    record=json.loads(raw)
    for name,meta in record['files'].items():
        p=FOLDER/name
        if p.is_symlink() or not p.resolve().is_relative_to(FOLDER.resolve()):raise ValueError(name)
        b=p.read_bytes()
        git=hashlib.sha1(('blob %d\0'%len(b)).encode()+b).hexdigest()
        if meta!=dict(git=git,sha256=sha(b),bytes=len(b)):raise ValueError(name)
    return record
def compile_units(out):
    verify()
    out.mkdir(parents=True,exist_ok=True)
    objects=[]
    for stem in ['main','AppDelegate','ViewController']:
        obj=out/(stem+'.o')
        sp.run([ndk/'clang.exe','-target','arm64-apple-ios'+DEPLOY,'-ffreestanding','-nostdinc','-fblocks',
            '-fobjc-arc','-fno-objc-exceptions','-fno-stack-protector','-Oz','-ffp-contract=off',
            '-fno-jump-tables','-fno-zero-initialized-in-bss','-Werror','-I',HEADERS,
            '-c',FOLDER/NAME/(stem+'.m'),'-o',obj],check=True)
        objects.append(obj)
    return objects
def refs(objects):
    return sorted(set(l.split(' U ',1)[-1].strip() for p in objects for l in sp.check_output([ndk/'llvm-nm.exe','-u',p],encoding='utf8').splitlines() if l.strip()))
def build(out):
    obj=compile_units(out)
    libs=json.loads((HEADERS/'imports.json').read_bytes())
    must=set(refs(obj))-{'_OBJC_CLASS_$_AppDelegate','_OBJC_CLASS_$_ViewController'}
    if {s for values in libs.values() for s in values}!=must|{'dyld_stub_binder'}:raise ValueError("unexpected imports")
    stubs=[]
    for i,(lib,names) in enumerate(libs.items()):
        p=out/f'sdk{i}.tbd'
        p.write_text(f"""--- !tapi-tbd
tbd-version: 4
targets: [ arm64-ios ]
install-name: '{lib}'
exports:
  - targets: [ arm64-ios ]
    symbols: [ {', '.join(names)} ]
...
""",encoding='ascii',newline='\n')
        stubs.append(p)
    exe=out/NAME
    sp.run([ndk/'ld.lld.exe','-flavor','darwin','-arch','arm64','-platform_version','ios',DEPLOY,DEPLOY,
        '-no_uuid','-no_adhoc_codesign','-no_fixup_chains','-o',exe,*obj,*stubs],check=True)
    for path,options in [('headers',['--private-headers']),('text',['-d','--no-show-raw-insn']),('bind',['--bind']),('meta',['--objc-meta-data'])]:
        with (out/(path+'.txt')).open('wb') as log:
            sp.run([ndk/'llvm-objdump.exe','--macho',*options,exe],stdout=log,check=True)
    return exe
def package(exe,out):
    record=verify()
    original=plistlib.loads((FOLDER/NAME/'Info.plist').read_bytes())
    data={k:original[k] for k in ['CFBundleDisplayName','CFBundlePackageType','CFBundleVersion','CFBundleShortVersionString','CFBundleInfoDictionaryVersion']}
    data.update(CFBundleExecutable=NAME,CFBundleName=NAME,CFBundleIdentifier='local.windeck.lab.hydratemate',
        MinimumOSVersion=DEPLOY,WinDeckComponentLicense=(FOLDER/'LICENSE').read_text('utf8'),
        WinDeckComponentSource='https://github.com/'+record['repo']+'/tree/'+record['commit'])
    plist=plistlib.dumps(data,fmt=plistlib.FMT_XML,sort_keys=True)
    code=exe.read_bytes()
    if len(code)>128*1024 or len(plist)>4096:raise ValueError('size')
    app=out/(NAME+'.app')
    app.mkdir(exist_ok=True,parents=True)
    ipa=out/(NAME+'.ipa')
    with zipfile.ZipFile(ipa,'w',allowZip64=False) as z:
        for rel,b in [('Info.plist',plist),(NAME,code)]:
            (app/rel).write_bytes(b)
            h=zipfile.ZipInfo('Payload/'+app.name+'/'+rel,(2026,1,1,0,0,0))
            h.create_system=3
            h.external_attr=(0o100755 if rel==NAME else 0o100644)<<16
            h.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(h,b)
    result=dict(id=data['CFBundleIdentifier'],plist=sha(plist),executable=sha(code),ipa=sha(ipa.read_bytes()),size=ipa.stat().st_size,guestBytes=len(code))
    (out/(NAME+'-MIT.txt')).write_bytes((FOLDER/'LICENSE').read_bytes())
    (out/'app.json').write_text(json.dumps(result,indent=2)+'\n',encoding='ascii',newline='\n')
    return result
def make(out):
    return package(build(out/'link'),out/'app')
if __name__=='__main__':print(json.dumps(make(work/'nine'),indent=2))
