# 把 d8 产出的 classes.dex 合并进 aapt2 生成的未签名 APK。
import sys
import zipfile

src, dex, dst = sys.argv[1], sys.argv[2], sys.argv[3]

with zipfile.ZipFile(src, "r") as zin:
    entries = [(info, zin.read(info.filename)) for info in zin.infolist()]

with open(dex, "rb") as f:
    dex_data = f.read()

with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as zout:
    for info, data in entries:
        zi = zipfile.ZipInfo(info.filename, info.date_time)
        zi.compress_type = info.compress_type
        zi.external_attr = info.external_attr
        zi.internal_attr = info.internal_attr
        zi.create_system = info.create_system
        zout.writestr(zi, data)
    zout.writestr("classes.dex", dex_data, zipfile.ZIP_DEFLATED)

print("   merged classes.dex (%d bytes) into %s" % (len(dex_data), dst))
