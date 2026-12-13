"""Check the load layout of Android arm64-v8a shared objects and PIE binaries."""
import argparse
import os
from pathlib import Path
import struct

PAGE_16K = 0x4000
PT_LOAD = 1
PT_GNU_STACK = 0x6474E551
PF_X = 1
PF_W = 2
ELF64 = struct.Struct("<16sHHIQQQIHHHHHH")
PHDR = struct.Struct("<IIQQQQQQ")
STACK_ERROR = "PT_GNU_STACK is executable"
DEFAULT_DIR = Path(__file__).resolve().parents[1] / "WinXclipse-0.9.6/app/src/stockLibs/arm64-v8a"


def audit_elf(path):
    # Treat incomplete tables as structural failures even for legacy 4K libraries.
    with open(path, "rb") as f:
        size = os.fstat(f.fileno()).st_size
        header = f.read(ELF64.size)
        if len(header) != ELF64.size:
            return ["truncated ELF header"]
        ident, typ, arch, version, _, phoff, _, _, hdr, stride, count, *_ = ELF64.unpack(header)
        if ident[:7] != b"\x7fELF\x02\x01\x01" or version != 1:
            return ["expected ELF64 little-endian v1"]
        if typ != 3 or arch != 183 or hdr != ELF64.size:
            return ["expected an AArch64 ET_DYN file"]
        if (stride != PHDR.size or not 1 <= count <= 1024 or phoff < hdr or phoff % 8
                or phoff + stride * count > size):
            return ["invalid program header table"]
        f.seek(phoff)
        table = f.read(stride * count)
        if len(table) != stride * count:
            return ["truncated program header table"]
    errors = []
    stacks, loads, code = 0, 0, False
    for i, (kind, flags, offset, addr, _, filesz, memsz, align) in enumerate(PHDR.iter_unpack(table)):
        if kind == PT_GNU_STACK:
            stacks += 1
            if flags & PF_X:
                errors.append(STACK_ERROR)
        elif kind == PT_LOAD:
            loads += 1
            code |= bool(filesz > 0 and flags & PF_X)
            if filesz > memsz or offset + filesz > size or addr + memsz > 1 << 64:
                errors.append(f"invalid load range in segment {i}")
            if (flags & PF_X) and (flags & PF_W):
                errors.append(f"writable code in segment {i}")
            if align < 2 or align & (align - 1) or (addr - offset) % align:
                errors.append(f"invalid load alignment in segment {i}")
            elif align < PAGE_16K:
                errors.append(f"PT_LOAD[{i}] align=0x{align:x} < 0x4000")
    if stacks != 1:
        errors.append(f"expected one GNU stack record, got {stacks}")
    if not loads or not code:
        errors.append("missing file-backed code segment")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dir", type=Path, default=DEFAULT_DIR, help="arm64-v8a library directory")
    directory = parser.parse_args().dir
    files = sorted(directory.glob("*.so"))
    if not files:
        parser.error(f"no .so files found in {directory}")
    failed = 0
    for lib in files:
        errors = audit_elf(lib)
        if errors:
            failed += 1
            print(f"FAIL {lib.name} ({lib.stat().st_size:,} B): {'; '.join(errors)}")
        else:
            print(f"OK   {lib.name} ({lib.stat().st_size:,} B): 16 KiB page-aligned + NX stack")
    print(f"{len(files)} ARM64 objects checked, {failed} failed")
    return int(bool(failed))


if __name__ == "__main__":
    raise SystemExit(main())
