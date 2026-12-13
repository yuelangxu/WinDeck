# Public media added after 1.7.3-public.1

This update replaces 47 new image files, 67 vector icons and 94 sound cues
with original geometric artwork and synthesized tones. The originals in the
engineering snapshot were not copied into this repository. Paths, image
dimensions and SVG view boxes are recorded in `PUBLIC_MEDIA_174.json` so the
application keeps its existing asset lookup and layout contracts. Run
`python tools/PublicMedia174.py` with Pillow and FFmpeg to regenerate them.

The new sounds are original quiet tones. They do not reproduce the sound
recordings distributed with Windows or macOS. The visual theme names indicate
layout inspiration; WinDeck is independent of Microsoft and Apple.
