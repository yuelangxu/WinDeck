"""Generate original geometric public-edition theme assets without reading source pixels.

Requires Python 3.11+, Pillow, FFmpeg and FFprobe. Only source image dimensions
and video stream/frame timing metadata are read. Use --sample before --apply.
"""
from __future__ import annotations

import argparse
from fractions import Fraction
import hashlib
import json
import math
from pathlib import Path
import re
import subprocess

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
DESKTOP = ROOT / "WinXclipse-0.9.6/app/src/main/assets/desktop"
FOLDERS = ("xp", "mac", "wallpapers")
IMAGE_SUFFIXES = {".png", ".jpg", ".jpeg", ".webp"}
PALETTES = (
    ((12, 37, 65), (18, 93, 115), (87, 203, 204)),
    ((27, 30, 72), (69, 76, 139), (152, 187, 233)),
    ((20, 51, 59), (34, 106, 102), (120, 214, 166)),
    ((39, 33, 67), (105, 73, 123), (221, 164, 194)),
    ((31, 49, 78), (65, 108, 152), (183, 214, 231)),
    ((31, 44, 61), (103, 94, 95), (225, 187, 147)),
)


def digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def seed_for(name: str) -> int:
    return int.from_bytes(hashlib.sha256(name.encode("utf-8")).digest()[:4], "big")


def blend(a, b, t):
    return tuple(round(x * (1 - t) + y * t) for x, y in zip(a, b))


def abstract(width: int, height: int, seed: int) -> Image.Image:
    top, bottom, accent = PALETTES[seed % len(PALETTES)]
    result = Image.new("RGB", (width, height))
    draw = ImageDraw.Draw(result)
    for y in range(height):
        draw.line((0, y, width, y), fill=blend(top, bottom, y / max(1, height - 1)))
    phase = (seed % 101) / 101 * math.tau
    for band in range(5):
        points = []
        for step in range(161):
            x = width * step / 160
            y = height * (.61 + band * .058 + .095 * math.sin(step / 160 * math.tau + phase + band * .21))
            points.append((x, y))
        draw.line(points, fill=blend(bottom, accent, .27 + band * .09), width=max(1, round(height * .012)), joint="curve")
    cx = width * (.68 + (seed % 9) / 100)
    cy = height * (.26 + (seed % 7) / 100)
    radius = min(width, height) * .18
    for index in range(4):
        r = radius * (1 - index * .19)
        draw.ellipse((cx-r, cy-r, cx+r, cy+r), outline=blend(bottom, accent, .50), width=max(1, round(height * .002)))
    return result


def symbol(draw: ImageDraw.ImageDraw, box, name: str, color, line: int):
    x0, y0, x1, y1 = box
    w, h = x1-x0, y1-y0
    def point(x, y): return (x0+x*w, y0+y*h)
    n = name.lower()
    if any(x in n for x in ("folder", "documents", "downloads", "pictures", "musicfolder", "videofolder")):
        draw.polygon([point(.08,.27), point(.38,.27), point(.46,.38), point(.92,.38), point(.86,.83), point(.08,.83)], fill=color)
        draw.line([point(.11,.47),point(.87,.47)],fill=(237,250,251,255),width=line)
    elif any(x in n for x in ("close", "stop", "xmark")):
        draw.line([point(.22,.22),point(.78,.78)], fill=color, width=line*2)
        draw.line([point(.22,.78),point(.78,.22)], fill=color, width=line*2)
    elif "minimize" in n:
        draw.line([point(.18,.75),point(.82,.75)], fill=color, width=line*2)
    elif any(x in n for x in ("maximize", "restore", "expand")):
        draw.rectangle((point(.19,.20),point(.81,.80)),outline=color,width=line)
        draw.line([point(.19,.33),point(.81,.33)],fill=color,width=line)
    elif any(x in n for x in ("back", "left")):
        draw.polygon([point(.18,.5),point(.58,.15),point(.58,.36),point(.85,.36),point(.85,.64),point(.58,.64),point(.58,.85)],fill=color)
    elif any(x in n for x in ("forward", "right", "more")):
        draw.polygon([point(.82,.5),point(.42,.15),point(.42,.36),point(.15,.36),point(.15,.64),point(.42,.64),point(.42,.85)],fill=color)
    elif any(x in n for x in ("up", "chevron")):
        draw.line([point(.20,.66),point(.50,.34),point(.80,.66)],fill=color,width=line*2)
    elif any(x in n for x in ("computer", "monitor", "desktop", "browser", "finder", "preview", "app")):
        draw.rounded_rectangle((point(.08,.14),point(.92,.70)),radius=max(1,line),outline=color,width=line)
        draw.line([point(.5,.70),point(.5,.88)],fill=color,width=line)
        draw.line([point(.30,.88),point(.70,.88)],fill=color,width=line)
    elif any(x in n for x in ("clock", "calendar")):
        draw.ellipse((point(.11,.11),point(.89,.89)),outline=color,width=line)
        draw.line([point(.5,.25),point(.5,.5),point(.70,.64)],fill=color,width=line)
    elif any(x in n for x in ("start", "flag", "logo", "launchpad", "games", "puzzle")):
        draw.polygon([point(.50,.10),point(.90,.82),point(.10,.82)],outline=color,fill=color)
        draw.ellipse((point(.40,.40),point(.60,.60)),fill=(245,252,253,255))
    elif any(x in n for x in ("search", "find", "magnifying")):
        draw.ellipse((point(.12,.10),point(.66,.64)),outline=color,width=line)
        draw.line([point(.60,.60),point(.90,.90)],fill=color,width=line*2)
    elif "power" in n:
        draw.arc((point(.14,.14),point(.86,.86)),315,225,fill=color,width=line*2)
        draw.line([point(.50,.08),point(.50,.50)],fill=color,width=line*2)
    else:
        draw.rounded_rectangle((point(.15,.11),point(.85,.89)),radius=max(1,line*2),outline=color,width=line)
        for y in (.36,.52,.68):draw.line([point(.30,y),point(.70,y)],fill=color,width=line)


def icon(width: int, height: int, name: str) -> Image.Image:
    # Work at a higher resolution for small UI sprites; keep the exact canvas.
    factor = 4 if max(width, height) < 600 else 1
    w, h = width*factor, height*factor
    result = Image.new("RGBA", (w,h), (0,0,0,0))
    draw = ImageDraw.Draw(result)
    seed = seed_for(name)
    top, bottom, accent = PALETTES[seed % len(PALETTES)]
    background = any(x in name.lower() for x in ("task", "title", "tray", "band", "bar", "frame", "caption", "menu-user"))
    if background or min(width,height) < 8:
        for y in range(h):draw.line((0,y,w,y),fill=(*blend(top,bottom,y/max(1,h-1)),255))
    if min(width,height) < 8:
        return result.resize((width,height),Image.Resampling.LANCZOS)
    if h >= w*2 and h % w == 0:
        cells = [(0,y,w,y+w) for y in range(0,h,w)]
    elif w >= h*2 and w % h == 0:
        cells = [(x,0,x+h,h) for x in range(0,w,h)]
    else:cells=[(0,0,w,h)]
    for i,cell in enumerate(cells):
        x0,y0,x1,y1=cell
        inset=min(x1-x0,y1-y0)*.10
        if background:
            draw.rectangle((x0,y0,x1-1,y1-1),outline=(*blend(bottom,accent,.5),255),width=max(1,factor))
        color=(*blend(accent,(244,253,254),min(.6,i*.12)),255)
        symbol(draw,(x0+inset,y0+inset,x1-inset,y1-inset),name,color,max(1,round(min(x1-x0,y1-y0)*.055)))
    return result.resize((width,height),Image.Resampling.LANCZOS)


def write_image(dest: Path, size, name: str):
    dest.parent.mkdir(parents=True,exist_ok=True)
    w,h=size
    wallpaper = dest.suffix.lower() in {".jpg",".jpeg",".webp"} or "preview" in name or max(w,h)>1000
    im=abstract(w,h,seed_for(name)) if wallpaper else icon(w,h,name)
    if dest.suffix.lower()==".webp":im.convert("RGB").save(dest,"WEBP",quality=88,method=5)
    elif dest.suffix.lower() in {".jpg",".jpeg"}:im.convert("RGB").save(dest,"JPEG",quality=91,optimize=True)
    else:im.save(dest,"PNG",optimize=True)


def probe(path: Path):
    data=json.loads(subprocess.check_output(["ffprobe","-v","error","-show_streams","-show_frames","-select_streams","v:0","-of","json",str(path)]))
    s=data["streams"][0]
    return {"width":s["width"],"height":s["height"],"avg_frame_rate":s["avg_frame_rate"],
            "time_base":s["time_base"],"duration":s["duration"],"nb_frames":int(s["nb_frames"]),
            "pts":[f["pts"] for f in data["frames"]]}


def write_video(dest: Path, meta, work: Path):
    work.mkdir(parents=True,exist_ok=True)
    background=work/(dest.stem+"-base.png")
    abstract(meta["width"],meta["height"],seed_for(dest.stem)).save(background,"PNG")
    frames=meta["nb_frames"]
    rate=meta["avg_frame_rate"]
    timebase=Fraction(meta["time_base"])
    # All selected source streams are CFR. Check this before keeping their cadence.
    assert all(Fraction(p)*timebase==Fraction(i)/Fraction(rate) for i,p in enumerate(meta["pts"]))
    filt=(f"zoompan=z='1.04+0.015*sin(on*2*PI/{frames})':"
          f"x='iw/2-iw/zoom/2+sin(on*2*PI/{frames})*iw/180':"
          f"y='ih/2-ih/zoom/2+cos(on*2*PI/{frames})*ih/180':"
          f"d=1:s={meta['width']}x{meta['height']}:fps={rate},format=yuv420p")
    pending=work/(dest.stem+"-new.mp4")
    subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-loop","1","-framerate",rate,
                    "-i",str(background),"-vf",filt,"-frames:v",str(frames),"-an","-c:v","libx264",
                    "-preset","ultrafast","-crf","25","-threads","2","-r",rate,
                    "-video_track_timescale",str(timebase.denominator),"-map_metadata","-1",
                    "-movflags","+faststart","-fflags","+bitexact","-flags:v","+bitexact",str(pending)],check=True)
    result=probe(pending)
    assert result==meta,(dest.name,{k:(meta[k],result[k]) for k in meta if meta[k]!=result[k]})
    # Decode the complete newly authored stream before replacing the file.
    subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-i",str(pending),"-f","null","-"],check=True)
    dest.parent.mkdir(parents=True,exist_ok=True)
    dest.write_bytes(pending.read_bytes())


def vector_path(key: str, box: str) -> str:
    x,y,w,h=map(float,box.split())
    def p(a,b):return f"{x+w*a:.5f},{y+h*b:.5f}"
    name=key.lower()
    if "xmark" in name or "close" in name:
        points=[(.18,.27),(.27,.18),(.5,.41),(.73,.18),(.82,.27),(.59,.5),(.82,.73),(.73,.82),(.5,.59),(.27,.82),(.18,.73),(.41,.5)]
    elif "chevron" in name:
        points=[(.25,.15),(.70,.50),(.25,.85),(.15,.73),(.47,.50),(.15,.27)]
    elif "apple.logo" in name:
        points=[(.50,.12),(.88,.80),(.12,.80)]
    else:
        n=seed_for(key)%3
        points=([(.20,.15),(.80,.15),(.80,.85),(.20,.85)] if n==0 else
                [(.5,.12),(.87,.5),(.5,.88),(.13,.5)] if n==1 else
                [(.18,.22),(.82,.22),(.82,.78),(.18,.78),(.18,.64),(.67,.64),(.67,.36),(.18,.36)])
    return "M "+" L ".join(p(a,b) for a,b in points)+" Z"


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sample",action="store_true")
    parser.add_argument("--apply",action="store_true")
    parser.add_argument("--work-dir",type=Path,default=ROOT/"work/public-artwork-173")
    args=parser.parse_args()
    if args.sample==args.apply:parser.error("Choose exactly one of --sample or --apply")
    work=args.work_dir.resolve();work.mkdir(parents=True,exist_ok=True)
    images=[]
    for folder in FOLDERS:
        for f in sorted((DESKTOP/folder).rglob("*")):
            if f.suffix.lower() in IMAGE_SUFFIXES:
                with Image.open(f) as im:size=im.size
                images.append({"path":f.relative_to(ROOT).as_posix(),"size":size,"old_sha256":digest(f)})
    videos=[{"path":f.relative_to(ROOT).as_posix(),"meta":probe(f),"old_sha256":digest(f)}
            for f in sorted((DESKTOP/"wallpapers").glob("*.mp4"))]
    if args.sample:
        icon_sample=next(x for x in images if x["path"].endswith("xp/computer.png"))
        write_image(work/"sample-computer.png",icon_sample["size"],"computer")
        write_image(work/"sample-wallpaper.jpg",(1280,720),"public-wave")
        shortest=min(videos,key=lambda x:float(x["meta"]["duration"]))
        write_video(work/"sample-video.mp4",shortest["meta"],work/"sample")
        (work/"sample.json").write_text(json.dumps({"icon":icon_sample,"video":shortest},indent=2))
        print("Sample icon and video generated; original dimensions and every video PTS preserved.",flush=True)
        return
    manifest={"images":images,"videos":videos}
    (work/"before.json").write_text(json.dumps(manifest,indent=2))
    for index,item in enumerate(images,1):
        target=ROOT/item["path"]
        write_image(target,item["size"],target.stem)
        with Image.open(target) as check:
            assert check.size==tuple(item["size"])
            check.verify()
        item["sha256"]=digest(target)
        item["changed"]=item["sha256"]!=item["old_sha256"]
        if index%50==0:print(f"Verified {index}/{len(images)} original images",flush=True)
    for index,item in enumerate(videos,1):
        target=ROOT/item["path"]
        write_video(target,item["meta"],work/"videos")
        item["sha256"]=digest(target)
        item["changed"]=item["sha256"]!=item["old_sha256"]
        print(f"Verified video {index}/{len(videos)}: {target.name}, {item['meta']['nb_frames']} exact timestamps",flush=True)
    styles=DESKTOP/"mac/styles.js"
    text=styles.read_text(encoding="utf-8-sig")
    prefix="window.macVectors="
    data=json.loads(text.split(prefix,1)[1].strip().removesuffix(";"))
    for key,value in data.items():value[2]=vector_path(key,value[0])
    styles.write_text(text.split(prefix,1)[0]+prefix+json.dumps(data,separators=(",",":"))+";\n",encoding="utf-8",newline="\n")
    assert len(data)==54
    catalog=DESKTOP/"wallpapers/list.js"
    text=catalog.read_text(encoding="utf-8-sig")
    match=re.search(r"window\.wallpaperCatalog\s*=\s*(\[.*\])\s*;?\s*$",text,re.S)
    assert match
    entries=json.loads(match.group(1))
    for index,item in enumerate(entries,1):
        item["name"]=f"Original {'Motion' if item.get('video') else 'Arcs'} {index:02d}"
    catalog.write_text("'use strict';\nwindow.wallpaperCatalog="+json.dumps(entries,indent=1)+";\n",encoding="utf-8",newline="\n")
    manifest["vectors"]=len(data)
    manifest["catalog_entries"]=len(entries)
    manifest["asset_bytes"]=sum((ROOT/x["path"]).stat().st_size for x in images+videos)
    (work/"verification.json").write_text(json.dumps(manifest,indent=2))
    print(f"Completed: {len(images)} images, {len(videos)} videos, {len(data)} vectors; {manifest['asset_bytes']} bytes.",flush=True)


if __name__=="__main__":main()
