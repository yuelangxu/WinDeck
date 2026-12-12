"""Prepare the WinDeck audio choices from independent sources. Python 3, numpy, scipy, ffmpeg with libvorbis."""
from pathlib import Path
from hashlib import sha256
from subprocess import run,PIPE
import json
import numpy as np
from scipy import signal

base = Path(__file__).resolve().parent.parent/'work'/'sounds'
base.mkdir(exist_ok=True,parents=True)
rate=44100
rng=np.random.default_rng(107)
groups = {
   # name / local source / output RMS, peak ceilings dBFS
   'startup':('Logon',-26,-9),
   'logoff':('Logoff Sound',-26,-12),
   'recycle':('Recycle',-29,-9),
   'notify':('Notify',-25,-9),
   'error':('Error',-24,-9),
   'menu':('Menu Command',-32,-14),
   'navigate':('Navigation Start',-31,-14),
}
def ff(*args,data=None):
    return run(['ffmpeg','-hide_banner','-loglevel','error','-y',*args],check=True,input=data,stdout=PIPE).stdout
def decode(path):
    return np.frombuffer(ff('-i',str(path),'-ac','1','-ar',str(rate),'-f','f32le','-'),np.float32).astype(float)
def samples(sec): return int(round(sec*rate))
def shape(n,a,d):
    t=np.arange(n)/rate
    return (1-np.exp(-t/a))*np.exp(-t/d)
def bell(out,at,freq,amp,tau,attack=.005):
    n=samples(at)
    t=np.arange(len(out)-n)/rate
    for mult,gain,rtime in [(1,1,1),(1.0028,.30,.9),(2.0037,.26,.68),(3.016,.12,.38),(4.079,.055,.25),(6.205,.04,.10)]:
        out[n:] += amp*gain*np.sin(np.pi*2*freq*mult*t)*shape(len(t),attack,rtime*tau)
def gliss(out,at,f0,f1,amp,tau):
    n=samples(at)
    t=np.arange(len(out)-n)/rate
    phase = f1*t+(f0-f1)*tau*(1-np.exp(-t/tau))
    out[n:] += amp*(np.sin(2*np.pi*phase)+.15*np.sin(4*np.pi*phase))*shape(len(t),.00055,tau)
def brush(out,at,cutoffs,amp,tau):
    n=samples(at)
    filt=signal.butter(2,cutoffs,'bandpass',fs=rate,output='sos')
    y=signal.sosfilt(filt,rng.standard_normal(len(out)-n))
    out[n:] += amp*y*shape(len(y),.0009,tau)
def room(y):
    out=y.copy()
    for delay,level in [(.014,.091),(.026,.056),(.041,.075),(.059,.044),(.073,.029),(.089,.014)]:
        n=samples(delay)
        if n<len(out): out[n:]+=y[:-n]*level
    return out
def compose(key):
    # Original, digitally generated waveforms. No input recordings, clips or MIDI.
    if key=='startup':
        out=np.zeros(samples(2.18))
        bell(out,0,246.94,.54,.48,.03)
        bell(out,.02,369.99,.61,.42,.016)
        bell(out,.173,554.37,.64,.31,.008)
        bell(out,.292,659.26,.44,.24)
        bell(out,.48,493.88,.60,.49,.017)
        bell(out,.503,739.99,.52,.38,.012)
        bell(out,.513,311.13,.35,.49,.038)
        bell(out,.54,987.77,.20,.41)
    if key=='logoff':
        out=np.zeros(samples(.84))
        bell(out,.002,739.99,.39,.17)
        bell(out,.054,493.88,.53,.19)
        bell(out,.128,369.99,.62,.205,.013)
        bell(out,.131,246.94,.43,.178,.023)
    if key=='recycle':
        out=np.zeros(samples(.42))
        for k in range(20):
            at=.012*k+rng.uniform(0,.016)
            brush(out,at,(rng.uniform(310,880),rng.uniform(2500,6500)),.81-.019*k,rng.uniform(.004,.023))
        gliss(out,.01,510,189,.33,.045)
        gliss(out,.161,350,235,.33,.032)
        gliss(out,.222,480,191,.58,.028)
    if key=='notify':
        out=np.zeros(samples(.83))
        bell(out,0,659.26,.64,.135,.004)
        bell(out,.078,987.77,.48,.18,.005)
        bell(out,.087,493.88,.25,.17,.005)
    if key=='error':
        out=np.zeros(samples(.66))
        bell(out,0,493.88,.65,.125,.002)
        bell(out,.097,329.63,.72,.14,.004)
        bell(out,.103,246.94,.54,.095,.007)
    if key=='menu':
        out=np.zeros(samples(.105))
        gliss(out,0,1420,760,.48,.011)
        brush(out,.002,(600,5500),.21,.008)
        gliss(out,.019,1620,1350,.23,.013)
    if key=='navigate':
        out=np.zeros(samples(.074))
        gliss(out,0,770,380,.54,.008)
        brush(out,0,(530,5300),.93,.007)
        brush(out,.015,(1600,6800),.93,.005)
    return room(out)
def rms(y): return np.sqrt(np.mean(y*y))
def peak(y): return np.max(np.abs(y))
def db(n): return 20*np.log10(max(float(n),1e-14))
def sha(path):return sha256(path.read_bytes()).hexdigest()

for folder in ('original',):
    d=base/folder
    d.mkdir(exist_ok=True)
    manifest={}
    for key,(wav,goal,limit) in groups.items():
        info={}
        if folder=='original':
            y=compose(key)
            info['source']='WinDeck synthesized sound, prepare.py'
        f=min(len(y)//5,samples(.035 if len(y)>rate*.5 else .008))
        y[-f:]*=np.cos(np.linspace(0,np.pi/2,f))**2
        y[:16]*=np.linspace(0,1,16)
        y*=10**(min(goal-db(rms(y)),limit-db(peak(y)))/20)
        path=d/(key+'.ogg')
        ff('-f','f32le','-ar',str(rate),'-ac','1','-i','-','-map_metadata','-1','-fflags','+bitexact','-flags:a','+bitexact','-c:a','libvorbis','-q:a','5',str(path),data=y.astype('<f4').tobytes())
        z=decode(path)
        assert abs(len(z)-len(y))<2048 and .01<peak(z)<.55 and z.size*2 < 850000
        info.update(sha256_output=sha(path),file_bytes=path.stat().st_size,mono_hz=rate,decoded_sec=round(z.size/rate,3),peak_dbfs=round(db(peak(z)),2),rms_dbfs=round(db(rms(z)),2))
        manifest[path.name]=info
        print(folder,key,info['decoded_sec'],info['peak_dbfs'],info['rms_dbfs'])
    (base/(folder+'.json')).write_text(json.dumps(manifest,indent=2)+'\n',encoding='utf-8')
    print(folder,sum(v['file_bytes'] for v in manifest.values()),'bytes')

# Original background tone for the public edition.
ff('-f','lavfi','-i','sine=frequency=220:duration=8',
   '-f','lavfi','-i','sine=frequency=329.63:duration=8',
   '-filter_complex','[0:a][1:a]amix=inputs=2:normalize=1,volume=0.05,afade=t=in:d=1,afade=t=out:st=6:d=2',
   '-map_metadata','-1',str(base/'default_music.mp3'))
