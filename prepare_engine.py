#!/usr/bin/env python3
"""Extract a minimal, relocated ARM64 runtime from the verified upstream APK."""
import hashlib, json, pathlib, sys, zipfile, shutil
root=pathlib.Path(__file__).parent
apk=pathlib.Path(sys.argv[1])
expected="3ca858c3c66d4cd4197df2e7d8182f10257492c66f3b74e3ed106d36e58746bd"
with apk.open("rb") as f:
    assert hashlib.file_digest(f,"sha256").hexdigest()==expected, "Unexpected upstream APK digest"
old=b"in.opensec.pibolt"; new=b"nl.fiechtor.agent"
assert len(old)==len(new)
out=root/"build/engine-pack"
if out.exists(): shutil.rmtree(out)
z=zipfile.ZipFile(apk)
m=json.loads(z.read("assets/engine/manifest.json"))
# Only the agent, glibc, and shell for compatibility. No Node, Python, git or MCP.
names={"libpibolt.so","libld.so","libc_so_6.so","libdl_so_2.so","libm_so_6.so",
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
m["package"]=[f for f in m["package"] if "assets/engine/package/"+f in z.namelist() and not any(part.startswith(".") for part in f.split("/"))]
for f in m["package"]:
    emit("assets/engine/package/"+f,z.read("assets/engine/package/"+f))
for p in z.namelist():
    if p.startswith("assets/engine/licenses/") and not p.endswith("/") and "/extensions/" not in p:
        emit(p,z.read(p))
emit("assets/engine/manifest.json",json.dumps(m).encode().replace(old,new))
