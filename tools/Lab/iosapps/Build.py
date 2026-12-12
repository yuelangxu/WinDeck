"""Rebuild the bundled iOS examples using Android NDK LLVM, without an Apple SDK."""
from pathlib import Path
import argparse
import hashlib
import sys
import uuid

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parents[2]
sys.path.insert(0, str(HERE / 'tools'))


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, default=REPOSITORY / 'work' / ('ios-examples-' + uuid.uuid4().hex[:12]))
    args = parser.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    import guests
    import bundles
    import pixel_guest
    import pixel_examples
    import story_guest
    for folder in ('controls', 'pixel', 'story', 'qoi', 'report'):
        (out / folder).mkdir(parents=True, exist_ok=True)
    guests.build_controls(out / 'controls')
    bundles.make(out / 'controls', out / 'control-apps', controls=True)
    pixel_guest.build(out / 'pixel')
    bundles.make(out / 'pixel', out / 'pixel-apps', reader=True)
    story_guest.make_all(out / 'story', out / 'story-apps')
    pixel_examples.make(out / 'qoi', out / 'report')
    assets = REPOSITORY / 'WinXclipse-0.9.6/app/src/main/assets/iosapps'
    count = 0
    for expected in sorted(assets.iterdir()):
        if not expected.name.lower().endswith(('.ipa.bin', '.qoi.bin')):
            continue
        candidates = list(out.rglob(expected.name[:-4]))
        if not any(digest(candidate) == digest(expected) for candidate in candidates):
            raise SystemExit('Rebuilt example differs from packaged asset: ' + expected.name)
        print('Verified ' + expected.name)
        count += 1
    if count != 11:
        raise SystemExit(f'Expected 11 packaged examples, found {count}.')
    print(f'Rebuilt and verified {count} packaged examples.')


if __name__ == '__main__':
    main()
