"""Recreate original public artwork and sound cues for the 1.7.3 update.

Inputs are only asset names, image dimensions, SVG view boxes and cue lengths
recorded in docs/PUBLIC_MEDIA_174.json. No private source pixels or audio are
read. Requires Pillow and ffmpeg.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import subprocess
import sys

from PublicArtwork173 import write_image

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "WinXclipse-0.9.6/app/src/main/assets/desktop"
SPEC = ROOT / "docs/PUBLIC_MEDIA_174.json"


def write_svg(path: Path, name: str, spec: dict) -> None:
    parts = [float(value) for value in spec["viewBox"].split()]
    if len(parts) != 4 or parts[2] <= 0 or parts[3] <= 0:
        raise ValueError(name)
    x, y, w, h = parts
    seed = int(hashlib.sha256(name.encode()).hexdigest()[:6], 16)
    colors = ("#74c9d7", "#9caaf0", "#b3daa6", "#f3bdab")
    color = colors[seed % len(colors)]
    width = spec.get("width") or str(int(w))
    height = spec.get("height") or str(int(h))
    # The two concentric shapes are intentionally distinct from supplied art.
    content = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" '
               f'height="{height}" viewBox="{x:g} {y:g} {w:g} {h:g}">'
               f'<rect x="{x+w*.14:g}" y="{y+h*.14:g}" width="{w*.72:g}" '
               f'height="{h*.72:g}" rx="{min(w,h)*.16:g}" fill="none" '
               f'stroke="{color}" stroke-width="{min(w,h)*.11:g}"/>'
               f'<circle cx="{x+w*.5:g}" cy="{y+h*.5:g}" r="{min(w,h)*.12:g}" '
               f'fill="{color}"/></svg>')
    path.write_text(content, encoding="utf-8")


def write_audio(path: Path, name: str, spec: dict) -> None:
    seed = int(hashlib.sha256(name.encode()).hexdigest()[:6], 16)
    frequency = 310 + seed % 540
    seconds = spec["seconds"]
    # A quiet original two-tone chime. The fade avoids hard click edges.
    filt = (f"sine=frequency={frequency}:sample_rate=44100:duration={seconds},"
            f"volume=0.10,afade=t=in:st=0:d=0.02,"
            f"afade=t=out:st={max(.02,seconds-.08):.3f}:d=0.08")
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                    "-f", "lavfi", "-i", filt, "-map_metadata", "-1", "-c:a",
                    "libvorbis", "-q:a", "3", str(path)], check=True)


def main() -> None:
    assets = json.loads(SPEC.read_text(encoding="utf-8"))
    for name, spec in sorted(assets.items()):
        path = BASE / name
        path.parent.mkdir(parents=True, exist_ok=True)
        if spec["kind"] == "image":
            write_image(path, (spec["width"], spec["height"]), name)
        elif spec["kind"] == "svg":
            write_svg(path, name, spec)
        elif spec["kind"] == "audio":
            write_audio(path, name, spec)
        else:
            raise ValueError(name)
    print(f"Generated {len(assets)} original public media assets")


if __name__ == "__main__":
    main()
