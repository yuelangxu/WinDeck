"""Generate original pixel art and independent raw expected colors, no external media."""
from pathlib import Path
import struct
def image(w,h,tags,ch=4):
    return b'qoif'+struct.pack('>IIBB',w,h,ch,0)+tags+bytes(7)+b'\x01'

def encode(sequence):
    # Fixture writer uses literal colors, cached table references and bounded runs.
    result=bytearray()
    prev=0xff000000
    slots=[0]*64
    i=0
    while i<len(sequence):
        color=sequence[i]
        if color==prev:
            n=1
            while n<62 and i+n<len(sequence) and sequence[i+n]==color:n+=1
            result.append(191+n)
            i+=n
            continue
        a,r,g,b=struct.pack('>I',color)
        index=(r*3+g*5+b*7+a*11)%64
        if slots[index]==color:result.append(index)
        elif prev>>24==a:result.extend([254,r,g,b])
        else:result.extend([255,r,g,b,a])
        prev=color
        slots[index]=color
        i+=1
    return bytes(result)

def make(out,report):
    palette=dict(zip('.+aobcywrdsk',[0xff101b3e,0xff293b70,0xff455d96,0xffff9a5a,0xff163857,0xff1c6380,
        0xffffdf7e,0xfffff6df,0xffea5950,0xff101829,0xff66e6ce,0x00000000]))
    examples={
        'Beacon':['...w............','...........d....','.+....+...ddd...','++++++yyydwywyyy','aaaaa++++.ddd.++',
            'oooooooooowrwooo','bbbbbcbbbbwrwbbb','cccscccccdddddcc','bbccbbscdddddddb'],
        'Orbit':['kkkkkkkkkkkkkkkk','kkkkkkoookkkkwkk','kkkkkooyyookkkkk','kkkkooorroooksss','kkkkrrooysssoakk',
            'kkkkasssooraakkk','kksssaarrraakkwk','kskkkkaaaakkkkkk','kkkkkkkkkkkkkkkk'],
    }
    out.mkdir(exist_ok=True,parents=True)
    expected=[]
    def add(name,payload,pixels):
        (out/(name+'.qoi')).write_bytes(payload)
        expected.append(name+' '+' '.join('%08x'%p for p in pixels))
    add('One',image(1,1,bytes([255,12,34,56,255])),[0xff0c2238])
    # RGB, DIFF(+1,0,-1), LUMA(+3,+2,+1), INDEX(first), RGBA, RUN(2).
    slot=(10*3+20*5+30*7+255*11)%64
    add('Six',image(7,1,bytes([254,10,20,30,0x79,0xa2,0x97,slot,255,200,100,0,128,193])),
        [0xff0a141e,0xff0b141d,0xff0e161e,0xff0a141e,0x80c86400,0x80c86400,0x80c86400])
    for name,rows in examples.items():
        assert len(rows)==9 and all(len(line)==16 for line in rows)
        pixels=[palette[c] for line in rows for c in line]
        add(name,image(16,9,encode(pixels)),pixels)
    (report/'expected-pixels.txt').write_text('\n'.join(expected)+'\n',encoding='ascii',newline='\n')
