import glob
import os
import struct
import sys

PAGE_16K = 0x4000
PT_LOAD = 1
PT_GNU_STACK = 0x6474E551
PF_X = 1


def audit_elf(path):
    with open(path, "rb") as f:
        data = f.read(65536)
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return [f"{path}: not ELF64 little-endian"]
    e_machine = struct.unpack_from("<H", data, 18)[0]
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    errs = []
    if e_machine != 183:
        errs.append(f"unexpected e_machine={e_machine}")
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, p_flags, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = struct.unpack_from("<IIQQQQQQ", data, off)
        if p_type == PT_LOAD:
            if p_align < PAGE_16K or (p_align % PAGE_16K) != 0:
                errs.append(f"PT_LOAD[{i}] align=0x{p_align:x} < 0x4000")
            if (p_vaddr % PAGE_16K) != (p_offset % PAGE_16K):
                errs.append(f"PT_LOAD[{i}] vaddr%16k != offset%16k")
        elif p_type == PT_GNU_STACK and (p_flags & PF_X):
            errs.append("PT_GNU_STACK is executable")
    return errs


def main():
    jnidir = os.path.join(os.path.dirname(__file__), "..", "WinXclipse-0.9.6", "app", "src", "stockLibs", "arm64-v8a")
    so_files = sorted(glob.glob(os.path.join(jnidir, "*.so")))
    if not so_files:
        print("No .so files found in", jnidir)
        sys.exit(1)
    failed = False
    for fp in so_files:
        errs = audit_elf(fp)
        sz = os.path.getsize(fp)
        if errs:
            failed = True
            print(f"FAIL {os.path.basename(fp)} ({sz:,} B): {'; '.join(errs)}")
        else:
            print(f"OK   {os.path.basename(fp)} ({sz:,} B): 16 KiB page-aligned + NX stack")
    if failed:
        sys.exit(1)


if __name__ == "__main__":
    main()
