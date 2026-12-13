"""Reviewed payloads used by the WinDeck source bundler and the independent APK verifier."""
from __future__ import annotations

import hashlib
from pathlib import Path
import re

PINS = Path(__file__).with_name("Assets.sha256")
LIST_HASH = "4b96a085947119f856006376c3e3766f8cb4697b738eb6a3698a6a4d64710b4b"
APK_VERIFIER = "app/libs/apkverify/WinDeck-ApkVerifier.jar"
APK_VERIFIER_HASH = "ba74ca58f8721062119ae1094e1dd929af6d70530133702e1530cdfd3d381ee6"


def load_pins(path: Path = PINS) -> dict[str, str]:
    body = path.read_bytes().replace(b"\r\n", b"\n")
    if hashlib.sha256(body).hexdigest() != LIST_HASH:
        raise ValueError("Unexpected WinDeck payload manifest")
    pins = {}
    for line in body.decode("ascii").splitlines():
        digest, name = line.split("  ", 1)
        if (not re.fullmatch("[0-9a-f]{64}", digest) or name in pins
                or not name.startswith("assets/") or "\\" in name
                or not all(re.fullmatch(r"[\w.+-]+", p) and p not in (".", "..") for p in name.split("/"))):
            raise ValueError("Malformed WinDeck payload manifest")
        pins[name] = digest
    return pins


def check_file(path: Path, digest: str) -> None:
    if not path.is_file() or path.is_symlink():
        raise ValueError("Missing reviewed file " + path.name)
    with path.open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != digest:
            raise ValueError("Wrong reviewed hash for " + path.name)


def check_inputs(project: Path) -> list[Path]:
    files = {project / APK_VERIFIER: APK_VERIFIER_HASH}
    files.update({project / "app/src/main" / name: digest for name, digest in load_pins().items()})
    for path, expected in files.items():
        check_file(path, expected)
    return list(files)

