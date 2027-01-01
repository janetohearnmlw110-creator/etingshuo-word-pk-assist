# 把 d8 产出的 classes.dex（以及可选的 native 库）合并进 aapt2 生成的未签名 APK。
import os
import sys
import zipfile

src, dex, dst = sys.argv[1], sys.argv[2], sys.argv[3]
libs_dir = sys.argv[4] if len(sys.argv) > 4 else None
extra_jni_dir = sys.argv[5] if len(sys.argv) > 5 else None

with zipfile.ZipFile(src, "r") as zin:
    entries = [(info, zin.read(info.filename)) for info in zin.infolist()]

with open(dex, "rb") as f:
    dex_data = f.read()

extra = []
seen_libs = set()

def collect_jni(jni):
    if os.path.isdir(jni):
        for abi in sorted(os.listdir(jni)):
            abi_dir = os.path.join(jni, abi)
            if not os.path.isdir(abi_dir):
                continue
            for name in sorted(os.listdir(abi_dir)):
                path = os.path.join(abi_dir, name)
                if os.path.isfile(path):
                    dest = "lib/%s/%s" % (abi, name)
                    if dest in seen_libs:
                        continue
                    seen_libs.add(dest)
                    with open(path, "rb") as f:
                        extra.append((dest, f.read()))

if libs_dir:
    collect_jni(os.path.join(libs_dir, "jni"))
if extra_jni_dir:
    collect_jni(extra_jni_dir)

with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for info, data in entries:
        zi = zipfile.ZipInfo(info.filename, info.date_time)
        zi.compress_type = info.compress_type
        zi.external_attr = info.external_attr
        zi.internal_attr = info.internal_attr
        zi.create_system = info.create_system
        zout.writestr(zi, data)
    zout.writestr("classes.dex", dex_data, zipfile.ZIP_DEFLATED)
    for name, data in extra:
        zout.writestr(name, data, zipfile.ZIP_DEFLATED)

print("   merged classes.dex (%d bytes) and %d native libs into %s" % (len(dex_data), len(extra), dst))
