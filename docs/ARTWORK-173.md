# Public 1.7.3 theme artwork

The public 1.7.3 edition replaces the new private-study theme media with original geometric artwork. The replacement contains no copied image pixels, system icon captures, Apple symbol geometry, photographs, wallpaper recordings or personal collection data.

The following resources were independently regenerated:

| Location | Original public-edition replacements |
| --- | --- |
| `desktop/xp` | 232 PNG files and one JPEG: geometric icons, controls, sprite strips, abstract theme previews and wallpaper |
| `desktop/mac` | 111 PNG files and two JPEGs: geometric icons and abstract wallpaper |
| `desktop/wallpapers` | 109 WebP pictures, 25 JPEG pictures and ten H.264 videos |
| `desktop/mac/styles.js` | 54 geometric vector symbols, retaining the existing lookup keys, view boxes and transforms |

The wallpaper catalog keeps its identifiers, category behavior, picture schedules, video paths and playback controls. Display names identify the new abstract artwork. Windows, Apple and historical theme identifiers remain interface compatibility labels; they do not identify copied artwork in these replacement files.

Only source canvas dimensions and video metadata were read. Every raster retains its exact original width and height. Each of the ten silent videos retains its original resolution, frame rate, time base, duration and every presentation timestamp: 6,467 timestamps in total. New videos show a gently moving view of an original geometric composition. They were fully decoded after encoding. No source video frame was used.

The reproducible generator is `tools/PublicArtwork173.py`. It requires Python 3.11+, Pillow, FFmpeg and FFprobe. It first supports a small sample without modifying product files, then regenerates and verifies the complete selected asset set:

```powershell
py -3 tools/PublicArtwork173.py --sample
py -3 tools/PublicArtwork173.py --apply
```

Original artwork and generator code are distributed under GPL-3.0, consistent with the application license. Existing application code and separately credited components retain their licenses. The public 1.7.1/1.7.2 artwork, audio and open-font replacements remain in use elsewhere in the application.

Validation of this export: all 480 image replacements decode and retain their dimensions, all ten videos decode and match the full timing contract, and all 54 vector records retain their keys, view boxes and transforms. None of the first generated image or video files matches its private-study source hash.
