#!/usr/bin/env python3
"""
Rewrites the hard-coded data directory of the upstream Winlator package
(/data/data/com.winlator/ and /data/user/0/com.winlator/) to the one of this fork
inside every bundled asset (tar.zst archives, json, box64rc) and prebuilt native lib.

The replacement package name MUST have the same length as "com.winlator" (12 chars),
because the paths are compiled into ELF binaries (glibc, wine, box64, mesa...).

Usage: patch_package_paths.py <app/src/main> <new.package> [--check]
"""
import io, os, sys, tarfile
import zstandard

OLD = "com.winlator"

def patterns(new):
    return [(f"/data/data/{OLD}/".encode(), f"/data/data/{new}/".encode()),
            (f"/data/user/0/{OLD}/".encode(), f"/data/user/0/{new}/".encode())]

def patch_bytes(data, pats):
    n = 0
    for a, b in pats:
        c = data.count(a)
        if c:
            data = data.replace(a, b); n += c
    return data, n

def patch_tzst(path, pats, check):
    raw = zstandard.ZstdDecompressor().stream_reader(open(path, "rb")).read()
    if not any(a in raw for a, _ in pats):
        return 0
    if check:
        return sum(raw.count(a) for a, _ in pats)
    src = tarfile.open(fileobj=io.BytesIO(raw), mode="r:")
    out = io.BytesIO()
    dst = tarfile.open(fileobj=out, mode="w:", format=src.format)
    total = 0
    for m in src.getmembers():
        data = None
        if m.isfile():
            data = src.extractfile(m).read()
            data, n = patch_bytes(data, pats); total += n
            m.size = len(data)
        if m.issym() or m.islnk():
            ln, n = patch_bytes(m.linkname.encode(), pats); total += n
            m.linkname = ln.decode()
        nm, n = patch_bytes(m.name.encode(), pats); total += n
        m.name = nm.decode()
        dst.addfile(m, io.BytesIO(data) if data is not None else None)
    dst.close()
    comp = zstandard.ZstdCompressor(level=19, threads=-1).compress(out.getvalue())
    with open(path, "wb") as f:
        f.write(comp)
    return total

def main():
    root, new = sys.argv[1], sys.argv[2]
    check = "--check" in sys.argv
    assert len(new) == len(OLD), f"package name must be {len(OLD)} chars long"
    pats = patterns(new)
    grand = 0
    for base in ("assets", "jniLibs"):
        for dp, _, files in os.walk(os.path.join(root, base)):
            for fn in files:
                p = os.path.join(dp, fn)
                if fn.endswith(".tzst"):
                    n = patch_tzst(p, pats, check)
                else:
                    data = open(p, "rb").read()
                    if check:
                        n = sum(data.count(a) for a, _ in pats)
                    else:
                        data, n = patch_bytes(data, pats)
                        if n:
                            open(p, "wb").write(data)
                if n:
                    print(f"{'found' if check else 'patched'} {n:5d}  {os.path.relpath(p, root)}")
                    grand += n
    print("total", grand)
    return 1 if (check and grand) else 0

if __name__ == "__main__":
    sys.exit(main())
