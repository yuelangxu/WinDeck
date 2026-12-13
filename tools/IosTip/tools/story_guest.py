"""Offline build of pinned upstream Objective-C translation units. No SDK, no guest bridge."""
from pathlib import Path
import subprocess as sp, json
from guests import ndk, root, work
import story_source as upstream

# (public name, path, source units, deployment version, original Info file)
APPS={
    'basic':('Basic','',['main.m','SASAppDelegate.m','SASViewController.m','classes/SASCalculator.m'],'14.0','Hesap Makinesi-Info.plist'),
    'pressure':('Pressure','PressureConverter',['main.m','LPAppDelegate.m','LPViewController.m'],'14.0','PressureConverter-Info.plist'),
    'temperature':('Temperature','temperature',['main.m','AppDelegate.m','TemperatureVC.m'],'16.0','temperature-Info.plist')
}
SCENE_APP=('Tip','TipCalculator',['main.m','AppDelegate.m','SceneDelegate.m','ViewController.m'],'16.4','Info.plist')
def app_config(component):
    return SCENE_APP if component=='tip' else APPS[component]
def compile_units(out,component='basic'):
    upstream.check(component=component)
    name,directory,units,deployment,original=app_config(component)
    src=root/'third_party'/component/directory
    out.mkdir(parents=True,exist_ok=True)
    objects=[]
    for name in units:
        obj=out/(component+'-'+Path(name).stem+'.o')
        sp.run([ndk/'clang.exe','-target','arm64-apple-ios'+deployment,'-ffreestanding','-nostdinc',
                '-fobjc-arc','-fno-objc-exceptions','-fno-stack-protector','-Oz','-ffp-contract=off',
                '-fno-jump-tables','-fno-zero-initialized-in-bss','-I',root/'samples/story','-I',src/'classes',
                '-c',src/name,'-o',obj],check=True)
        objects.append(obj)
    return objects

def build(out,component='basic'):
    deploy=app_config(component)[3]
    objects=compile_units(out,component)
    libs=json.loads((root/'samples/story/imports.json').read_bytes())
    stubs=[]
    for i,(library,names) in enumerate(libs.items()):
        path=out/f'{component}-{i}.tbd'
        path.write_text(f"""--- !tapi-tbd
tbd-version: 4
targets: [ arm64-ios ]
install-name: '{library}'
exports:
  - targets: [ arm64-ios ]
    symbols: [ {', '.join(names)} ]
...
""",encoding='ascii',newline='\n')
        stubs.append(path)
    sp.run([ndk/'ld.lld.exe','-flavor','darwin','-arch','arm64','-platform_version','ios',deploy,deploy,
            '-no_uuid','-no_adhoc_codesign','-fixup_chains' if deploy in ('16.0','16.4') else '-no_fixup_chains','-o',out/component,*objects,*stubs],check=True)
    for log,opts in [(component,['-d','--indirect-symbols','--bind','--lazy-bind','--dylibs-used']),
                     (component+'-meta',['--objc-meta-data','--section-headers'])]:
        (out/(log+'.txt')).write_bytes(sp.check_output([ndk/'llvm-objdump.exe','--macho',*opts,component],cwd=out))
    return out/component

def package(guest,out,component='basic'):
    import hashlib,plistlib,zipfile
    sha=lambda b:hashlib.sha256(b).hexdigest()
    name,source,units,deploy,template=app_config(component)
    base=root/'third_party'/component
    directory=base/source
    application=out/(name+'.app')
    target='Base.lproj/Main.storyboard'
    original=plistlib.loads((directory/template).read_bytes())
    is_scene=component=='tip'
    if is_scene:
        config=original['UIApplicationSceneManifest']
        assert not config['UIApplicationSupportsMultipleScenes']
        assert config['UISceneConfigurations']['UIWindowSceneSessionRoleApplication'][0]['UISceneStoryboardFile']=='Main'
        source_repo,revision=upstream.TIP
    else:
        assert original['UIMainStoryboardFile']=='Main' and original['CFBundlePackageType']=='APPL'
        source_repo,revision=upstream.PINS[component]
    data=(directory/target).read_bytes()
    (application/'Base.lproj').mkdir(exist_ok=True,parents=True)
    original_license=(base/'LICENSE').read_text('utf-8')
    meta=dict(CFBundleExecutable=name,CFBundleName=name,CFBundleDisplayName=name,CFBundleIdentifier='local.windeck.lab.'+component,
              CFBundleVersion='8' if is_scene else '7',CFBundleShortVersionString='1.0' if is_scene else original['CFBundleShortVersionString'],
              CFBundlePackageType='APPL' if is_scene else original['CFBundlePackageType'],CFBundleInfoDictionaryVersion='6.0' if is_scene else original['CFBundleInfoDictionaryVersion'],
              MinimumOSVersion=deploy,WinDeckStoryboardSHA256=sha(data),
              WinDeckComponentLicense=original_license,WinDeckComponentSource='https://github.com/'+source_repo+'/tree/'+revision)
    if is_scene:meta['UIApplicationSceneManifest']=config
    else:meta['UIMainStoryboardFile']=original['UIMainStoryboardFile']
    info=plistlib.dumps(meta,fmt=plistlib.FMT_BINARY,sort_keys=True)
    assert len(info)<=4096 and plistlib.loads(info)==meta
    code=(guest/component).read_bytes()
    ipa=out/(name+'.ipa')
    with zipfile.ZipFile(ipa,'w',allowZip64=False) as z:
        for rel,payload in [('Info.plist',info),(name,code),(target,data)]:
            (application/rel).write_bytes(payload)
            h=zipfile.ZipInfo('Payload/'+application.name+'/'+rel,(2026,1,1,0,0,0))
            h.create_system=3
            h.external_attr=(0o100755 if rel==name else 0o100644)<<16
            h.compress_type=zipfile.ZIP_DEFLATED
            z.writestr(h,payload)
    result=dict(id=meta['CFBundleIdentifier'],plist=sha(info),executable=sha(code),storyboard=sha(data),
                ipa=sha(ipa.read_bytes()),size=ipa.stat().st_size,guestBytes=len(code))
    (out/(name+'-MIT.txt')).write_bytes((base/'LICENSE').read_bytes())
    return result

def make_all(guest,out):
    result={}
    for component,(name,*_) in dict(APPS,tip=SCENE_APP).items():
        build(guest,component)
        result[name]=package(guest,out,component)
    (out/'apps.json').write_text(json.dumps(result,indent=2)+'\n',encoding='ascii',newline='\n')
    return result

if __name__=='__main__':
    folder=work/'eight'
    print(make_all(folder/'link',folder/'story'))
