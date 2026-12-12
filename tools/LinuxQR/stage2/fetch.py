"""Rebuild the three independent musl assets from pinned, signed Alpine packages."""
import sys
from pathlib import Path
here=Path(__file__).resolve().parent
sys.path.insert(0,str(here.parent))
from build import unpack,fetch,build,sha
source="https://dl-cdn.alpinelinux.org/alpine/v3.22/"
items=[
("main","musl-1.2.5-r13.apk","d616c430bcbe0bf452b7f6ea2669f2cad14e85644a7599f4f495115d021742ef","lib/ld-musl-aarch64.so.1"),
("community","cmark-0.31.1-r0.apk","03b0c36fac4bcc3b5212d710866e0136c902d2d85587250de951130ddba3195e","usr/bin/cmark"),
("community","libcmark-0.31.1-r0.apk","5379fc81db1734389474b842c4c689b14595850ece6a627ec722751f742ce7fa","usr/lib/libcmark.so.0.31.1")]
for repo,name,digest,member in items:
    archive=unpack(fetch(name,source+repo+"/aarch64/"+name,digest))
    entry=archive.getmember(member)
    if not entry.isfile(): raise ValueError("Regular binary required")
    data=archive.extractfile(entry).read()
    target=build/(Path(member).name+".bin")
    target.write_bytes(data)
    print(target.name,len(data),sha(data))
fetch("cmark-COPYING.txt","https://raw.githubusercontent.com/commonmark/cmark/0.31.1/COPYING","c22e885f33b821bddb24cf007145e5540655b6c0f403e49e6c76a93c28e6d9a9")
