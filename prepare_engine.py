#!/usr/bin/env python3
"""Build a minimal, relocated ARM64 runtime: glibc, bash, certificates and terminfo from the verified
upstream Android APK, the engine and its package files from the verified Pi-Bolt linux-arm64 release."""
import hashlib, json, pathlib, re, struct, sys, tarfile, zipfile, shutil
root=pathlib.Path(__file__).parent
apk,release=map(pathlib.Path,sys.argv[1:3])
VERSION,PI_VERSION="1.6.0","1.10.0"
WEBKIT="d28f16e5cc234c19054d7edec2a2de5519500a1f"
URL=f"https://github.com/opensec-git/Pi-Bolt/releases/download/pi-bolt-v{VERSION}/pi-bolt-linux-arm64.tar.gz"
SHA256="da5ffcab0086b88157cba9b38a83eff43e9eab293bfaae8d6cfabd2ba11773c9"
expected="3ca858c3c66d4cd4197df2e7d8182f10257492c66f3b74e3ed106d36e58746bd"
with apk.open("rb") as f:
    assert hashlib.file_digest(f,"sha256").hexdigest()==expected, "Unexpected upstream APK digest"
with release.open("rb") as f:
    assert hashlib.file_digest(f,"sha256").hexdigest()==SHA256, "Unexpected engine release digest"
old=b"in.opensec.pibolt"; new=b"nl.fiechtor.agent"
assert len(old)==len(new)
out=root/"build/engine-pack"
if out.exists(): shutil.rmtree(out)
z=zipfile.ZipFile(apk)
m=json.loads(z.read("assets/engine/manifest.json"))
# Only the agent, glibc, and shell for compatibility. No Node, Python, git or MCP.
names={"libld.so","libc_so_6.so","libdl_so_2.so","libm_so_6.so",
       "libpthread_so_0.so","libresolv_so_2.so","libgcc_s_so_1.so",
       "libbash_exe.so","libtinfo_so_6.so"}
m["links"]=[x for x in m["links"] if x["target"] in names]
m["files"]=[x for x in m["files"] if x["path"].startswith(("etc/ssl/","share/terminfo/"))]
m["extensions"]=[]; m["trees"]=[]; m["runtimes"]=[]
m["env"]={k:v for k,v in m["env"].items() if not k.startswith("GIT_")}
def emit(name,data):
    p=out/name; p.parent.mkdir(parents=True,exist_ok=True)
    p.write_bytes(data)
for name in sorted(names):
    path="lib/arm64-v8a/"+name
    data=z.read(path); count=data.count(old)
    emit(path,data.replace(old,new)); print(name, len(data), "prefix patches",count)
for f in m["files"]: emit("assets/"+f["asset"],z.read("assets/"+f["asset"]))
for p in z.namelist():
    if p.startswith("assets/engine/licenses/") and not p.endswith("/") and "/extensions/" not in p:
        emit(p,z.read(p))

# The engine comes from the release, not the APK.
# Read it in one pass: seeking back in a gzip stream decompresses it again from the start.
with tarfile.open(release) as t: files={x.name.split("/",1)[1]:t.extractfile(x).read() for x in t if x.isfile()}

# Rewrite PT_INTERP inside its existing room, as upstream's Android assembler does.
binary=bytearray(files["pi"])
loader=(m["prefix"].encode().replace(old,new))+b"/lib/ld-linux-aarch64.so.1"
phoff=struct.unpack_from("<Q",binary,32)[0]; size,count=struct.unpack_from("<HH",binary,54)
for header in range(phoff,phoff+size*count,size):
    if struct.unpack_from("<I",binary,header)[0]==3:
        offset,room=struct.unpack_from("<Q",binary,header+8)[0],struct.unpack_from("<Q",binary,header+32)[0]
        assert len(loader)<room, "No room for the loader path"
        binary[offset:offset+room]=loader.ljust(room,b"\0")
        break
else: sys.exit("No PT_INTERP in the engine")
emit("lib/arm64-v8a/libpibolt.so",binary)

# aapt2 drops hidden files and directories starting with "_".
tops={"theme","export-html","assets","package.json","README.md","docs","examples","photon_rs_bg.wasm"}
m["package"]=sorted(n for n in files if n.split("/")[0] in tops
    and not any(p.startswith(".") for p in n.split("/")) and not any(p.startswith("_") for p in n.split("/")[:-1]))
for f in m["package"]: emit("assets/engine/package/"+f,files[f])

licenses="assets/engine/licenses/"
for f in ("LICENSE","LICENSE.pi","THIRD_PARTY_NOTICES.md"): emit(licenses+"pi-bolt/"+f,files[f])
emit(licenses+"texts/LGPL-2.0",(root/"licenses/LGPL-2.0").read_bytes())
versions,replaced=re.subn(r"^Pi-Bolt engine .*$",f"Pi-Bolt engine {VERSION}, Pi {PI_VERSION} ({URL}, sha256 {SHA256})\nWebKit/JavaScriptCore {WEBKIT} (https://github.com/oven-sh/WebKit) + Pi-Bolt's patches/webkit.patch",
    (out/licenses/"VERSIONS.txt").read_text(),flags=re.M)
assert replaced==1, "VERSIONS.txt has no engine line"
emit(licenses+"VERSIONS.txt",versions.encode())
note=f"""# Agent Lab's engine

Agent Lab ships Pi-Bolt {VERSION} (Pi {PI_VERSION}) from its linux-arm64 release, not the engine of the upstream
Android app described below; its only change is the program interpreter path. Its licences and notices are in
`pi-bolt/`, and apply in place of anything below about the engine.

It links a modified JavaScriptCore (LGPL-2.0, `texts/LGPL-2.0`). Each Agent Lab release attaches the exact engine
source next to the APK: `pi-bolt-{VERSION}-source.tar.gz` (Pi-Bolt, with `patches/webkit.patch` and build
instructions) and `webkit-{WEBKIT[:12]}-source.tar.xz` (the WebKit commit the patch applies to).

"""
emit(licenses+"THIRD_PARTY_NOTICES.md",note.encode()+(out/licenses/"THIRD_PARTY_NOTICES.md").read_bytes())

m["engine"]=VERSION
# Engine.java re-extracts the pack when this changes.
digest=hashlib.sha256(m["packFingerprint"].encode()+binary)
for f in m["package"]: digest.update(f.encode()+b"\0"+hashlib.sha256((out/"assets/engine/package"/f).read_bytes()).digest())
m["packFingerprint"]=digest.hexdigest()
emit("assets/engine/manifest.json",json.dumps(m).encode().replace(old,new))
