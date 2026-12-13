"""Verify pinned MIT sources without network. --fetch only fills missing files, never runs them."""
import hashlib, json, sys
from pathlib import Path

root=Path(__file__).resolve().parents[1]
folder=root/'third_party/basic'
PIN='e3217e5ec6f1869ce964de6a55d1e3040d0d252b'

PINS={
 'basic':('sakirsensoy/iosBasicCalculator',PIN),
 'pressure':('cybergrouch/PressureConverter','1b880920f51e59a43899c961d77ab4aaeab14258'),
 'temperature':('codepath/ios_temperature','3d1d953a0652b0e4077fdb99b4944f25376f3b20')
}
TIP=('ndubauskas/TipCalculator','52bf92ae4df36e3202b63cc2d202bacba2e8c111')
def check(fetch=False,component='basic'):
    folder=root/'third_party'/component
    repo,revision=TIP if component=='tip' else PINS[component]
    from urllib.parse import quote
    pin=json.loads((folder/'source.json').read_bytes())
    if (pin['repo'],pin['commit'])!=(repo,revision):raise ValueError(component)
    entries={}
    for p,expected in pin['files'].items():
        file=folder/p
        if not file.resolve().is_relative_to(folder) or file.is_symlink():raise ValueError(p)
        if fetch and not file.exists():
            from urllib.request import urlopen
            with urlopen(f'https://raw.githubusercontent.com/{pin["repo"]}/{revision}/{quote(p)}',timeout=15) as r:
                b=r.read(65537)
        else:b=file.read_bytes()
        blob=hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()
        if len(b)>65536 or blob!=expected:raise ValueError(p+' blob mismatch '+blob)
        if not file.is_file():
            file.parent.mkdir(exist_ok=True,parents=True)
            with file.open('xb') as f:f.write(b)
        entries[p]=dict(git=blob,bytes=len(b),sha256=hashlib.sha256(b).hexdigest())
    return dict(source=pin['repo'],commit=revision,files=entries)
def all_sources(fetch=False):return {name:check(fetch,name) for name in PINS}
if __name__=='__main__':
    fetch='--fetch' in sys.argv
    print(json.dumps(dict(all_sources(fetch),tip=check(fetch,'tip')),indent=2))
