#!/usr/bin/env python3
"""PROTOTYPE (#32): put a Pi-Bolt linux-arm64 release into an already extracted engine pack.
glibc, bash, certificates and terminfo stay as they are.

    python3 swap_engine.py <build/engine-pack> <unpacked pi-bolt-linux-arm64 dir> <version>
"""
import hashlib, json, pathlib, shutil, struct, sys

pack, engine, version = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]), sys.argv[3]
manifest_path = pack / "assets/engine/manifest.json"
manifest = json.loads(manifest_path.read_text())

# Rewrite PT_INTERP inside its existing room, as upstream's assemble.py does.
binary = bytearray((engine / "pi").read_bytes())
loader = (manifest["prefix"] + "/lib/ld-linux-aarch64.so.1").encode()
phoff = struct.unpack_from("<Q", binary, 32)[0]
size, count = struct.unpack_from("<HH", binary, 54)
for i in range(count):
    header = phoff + i * size
    if struct.unpack_from("<I", binary, header)[0] == 3:
        offset, room = struct.unpack_from("<Q", binary, header + 8)[0], struct.unpack_from("<Q", binary, header + 32)[0]
        assert len(loader) < room, "no room for the loader path"
        binary[offset:offset + room] = loader.ljust(room, b"\0")
        break
else:
    sys.exit("no PT_INTERP")
(pack / "lib/arm64-v8a/libpibolt.so").write_bytes(binary)

keep = ["theme", "export-html", "assets", "package.json", "README.md", "docs", "examples", "skills", "photon_rs_bg.wasm"]
destination = pack / "assets/engine/package"
shutil.rmtree(destination)
names = []
for top in keep:
    source = engine / top
    for path in sorted([source] if source.is_file() else source.rglob("*")):
        relative = path.relative_to(engine)
        # aapt2 drops hidden files and directories starting with "_".
        if not path.is_file() or any(p.startswith(".") for p in relative.parts) or any(p.startswith("_") for p in relative.parts[:-1]):
            continue
        (destination / relative).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, destination / relative)
        names.append(relative.as_posix())
manifest["engine"], manifest["package"] = version, names
manifest["packFingerprint"] = hashlib.sha256(bytes(binary) + "\n".join(names).encode()).hexdigest()
manifest_path.write_text(json.dumps(manifest))
print(f"engine {version}: {len(binary)} bytes, {len(names)} package files")
