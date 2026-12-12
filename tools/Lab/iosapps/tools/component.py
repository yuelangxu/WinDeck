"""Offline verification, optional explicit recovery of upstream bytes at an immutable commit."""
from pathlib import Path
import json,hashlib,sys,urllib.request
folder=Path(__file__).resolve().parents[1]/'third_party/flatcolors'
def check(fetch=False):
    spec=json.loads((folder/'source.json').read_text('utf8'))
    hashes={}
    for p,want in spec['files'].items():
        target=folder/p
        if not target.is_file() and fetch:
            url='https://raw.githubusercontent.com/'+spec['repository']+'/'+spec['commit']+'/'+p
            with urllib.request.urlopen(url,timeout=20) as r:raw=r.read(100000)
        else:raw=target.read_bytes()
        blob=hashlib.sha1(b'blob '+str(len(raw)).encode()+bytes(1)+raw).hexdigest()
        if blob!=want:raise ValueError('Upstream blob mismatch: '+p)
        if not target.exists():
            target.parent.mkdir(parents=True,exist_ok=True)
            with target.open('xb') as dst:dst.write(raw)
        hashes[p]=hashlib.sha256(raw).hexdigest()
    return hashes
if __name__=='__main__':print(json.dumps(check('--fetch' in sys.argv),indent=2))
