"""Construct original, unsigned iOS application directories and reproducible IPA containers."""
import hashlib,json,plistlib,zipfile,sys
from pathlib import Path
from guests import build,build_duet,root,work

def sha(data):return hashlib.sha256(data).hexdigest()
def make(guest,out,controls=False,reader=False):
    info={}
    out.mkdir(exist_ok=True,parents=True)
    for name in (('PixelDesk',) if reader else ('Rating','Meter','Track') if controls else ('Panel','Chroma','Pace','Duet')):
        executable=(guest/('pixelios' if reader else name.lower())).read_bytes()
        ident='local.windeck.lab.'+name.lower()
        meta=dict(CFBundleName=name,CFBundleDisplayName=name,CFBundleVersion='4' if name=='Duet' else '2',
                  CFBundleShortVersionString='0.4' if name=='Duet' else '0.3' if name=='Pace' else '0.2',CFBundleInfoDictionaryVersion='6.0',
                  CFBundleExecutable=name,CFBundleIdentifier=ident,CFBundlePackageType='APPL',
                  CFBundleSupportedPlatforms=['iPhoneOS'],UIDeviceFamily=[1,2],MinimumOSVersion='10.0')
        if name=='Duet':
            import component
            meta['WinDeckComponentLicense']=(component.folder/'LICENSE').read_text('utf8')
            meta['WinDeckComponentSource']='https://github.com/mokagio/UIColor-FlatColors/tree/'+json.loads((component.folder/'source.json').read_text())['commit']
        if controls:
            import rating
            for field in ['CFBundleSupportedPlatforms','UIDeviceFamily']: del meta[field]
            meta.update(CFBundleVersion='5',CFBundleShortVersionString='0.5',
                        WinDeckComponentLicense=(rating.folder/'LICENSE').read_text('utf8'),
                        WinDeckComponentSource='https://github.com/maplelover/TVStarRatingControl/tree/'+json.loads((rating.folder/'source.json').read_text())['commit'])
            if name=='Track':
                del meta['WinDeckComponentLicense'],meta['WinDeckComponentSource']
        if reader:
            import qoi_source
            for field in ['CFBundleSupportedPlatforms','UIDeviceFamily']: del meta[field]
            meta.update(CFBundleVersion='6',CFBundleShortVersionString='0.6',MinimumOSVersion='14.0',
                WinDeckComponentLicense='Copyright (c) 2021, Dominic Szablewski - https://phoboslab.org\n'+(qoi_source.folder/'LICENSE').read_text('utf8'),
                WinDeckComponentSource='https://github.com/phoboslab/qoi/tree/'+json.loads((qoi_source.folder/'source.json').read_text())['commit'])
        plist=plistlib.dumps(meta,fmt=plistlib.FMT_XML,sort_keys=True)
        app=out/(name+'.app')
        app.mkdir()
        ipa=out/(name+'.ipa')
        with zipfile.ZipFile(ipa,'x',allowZip64=False) as archive:
            for item,b,mode in [('Info.plist',plist,0o100644),(name,executable,0o100755)]:
                (app/item).write_bytes(b)
                itemInfo=zipfile.ZipInfo('Payload/'+app.name+'/'+item,(2026,1,1,0,0,0))
                itemInfo.create_system=3
                itemInfo.external_attr=mode<<16
                itemInfo.compress_type=zipfile.ZIP_DEFLATED if name in ('Chroma','Meter') else zipfile.ZIP_STORED
                archive.writestr(itemInfo,b)
        with zipfile.ZipFile(ipa) as archive:
            assert archive.testzip() is None and len(archive.namelist())==2
            prefix='Payload/'+app.name+'/'
            headers=plistlib.loads(archive.read(prefix+'Info.plist'))
            assert headers==meta and archive.read(prefix+headers['CFBundleExecutable'])==executable
        info[name]=dict(id=ident,plist=sha(plist),executable=sha(executable),ipa=sha(ipa.read_bytes()),
                        size=ipa.stat().st_size,guestBytes=len(executable))
    (out/'apps.json').write_text(json.dumps(info,indent=2)+'\n',encoding='ascii',newline='\n')
    return info
if __name__=='__main__':
    import tempfile
    directory=Path(tempfile.mkdtemp(prefix='apps-',dir=work))
    build(directory/'guests')
    build_duet(directory/'guests')
    result=make(directory/'guests',directory/'apps')
    print(directory/'apps')
    print(json.dumps(result,indent=2))
