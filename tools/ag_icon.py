# -*- coding: utf-8 -*-
"""用 androguard 精确解析 launcher icon 资源并导出 PNG"""
import os, re, sys, json, io, zipfile, traceback
from PIL import Image

CACHE = r"D:\project\CarStore\_apk_cache"
ICONDIR = os.path.join(CACHE, "icons")
os.makedirs(ICONDIR, exist_ok=True)


def density_rank(p):
    for k, v in (("xxxhdpi", 7), ("xxhdpi", 6), ("xhdpi", 5), ("hdpi", 4),
                 ("mdpi", 3), ("ldpi", 2), ("anydpi", 1)):
        if k in p:
            return v
    return 0


def resolve_icon(apk_path):
    from androguard.core.apk import APK
    a = APK(apk_path)
    pkg = a.get_package()
    ver = a.get_androidversion_name()
    icons = a.get_app_icon() or ""
    if isinstance(icons, str):
        icons = [icons] if icons else []
    zf = zipfile.ZipFile(apk_path)
    names = set(zf.namelist())
    cands = [i for i in icons if i in names]
    # app_icon 可能是 adaptive xml
    imgs = [c for c in cands if re.search(r"\.(png|webp|jpg)$", c, re.I)]
    xmls = [c for c in cands if c.lower().endswith(".xml")]
    if imgs:
        imgs.sort(key=lambda p: (density_rank(p), len(zf.read(p))), reverse=True)
        return pkg, ver, imgs[0], zf, "direct"
    for x in xmls:
        blob = zf.read(x)
        refs = [r.decode() for r in re.findall(rb"res/[\w\-./]+\.(?:png|webp)", blob)]
        refs = [r for r in set(refs) if r in names]
        if refs:
            refs.sort(key=density_rank, reverse=True)
            return pkg, ver, refs[0], zf, "adaptive:" + x
    # 最后兜底：mipmap 里 ic_launcher
    good = [n for n in names if re.search(r"mipmap[\w\-/]*/(ic_launcher|app_icon|ic_app)[\w\-\.]*\.(png|webp)$", n, re.I)]
    if good:
        good.sort(key=density_rank, reverse=True)
        return pkg, ver, good[0], zf, "mipmap-fallback"
    return pkg, ver, None, zf, "none"


def main():
    targets = sys.argv[1:]
    metas = []
    for f in sorted(os.listdir(CACHE)):
        if not f.endswith(".apk"):
            continue
        if targets and not any(t in f for t in targets):
            continue
        full = os.path.join(CACHE, f)
        try:
            pkg, ver, inner, zf, how = resolve_icon(full)
        except Exception as e:
            print("%s | ERROR %s" % (f, e)); continue
        out = ""
        if inner:
            im = Image.open(io.BytesIO(zf.read(inner))).convert("RGBA")
            side = max(im.size)
            if side > 192:
                im = im.resize((int(im.size[0] * 192.0 / side), int(im.size[1] * 192.0 / side)), Image.LANCZOS)
            out = os.path.join(ICONDIR, f[:-4] + ".png")
            im.save(out, "PNG")
        print("%s | %s | %s | %s | %s | %s" % (f, pkg, ver, inner, how,
                                                "%dx%d" % Image.open(out).size if out else "NONE"))
        metas.append({"file": f, "apk": full, "pkg": pkg, "versionName": ver,
                      "iconInner": inner or "", "icon": out, "how": how})
    mp = os.path.join(CACHE, "ag_meta.json")
    old = {}
    if os.path.exists(mp):
        try:
            for m in json.load(open(mp, encoding="utf-8")):
                old[m["file"]] = m
        except Exception:
            old = {}
    for m in metas:
        old[m["file"]] = m
    json.dump(list(old.values()), open(mp, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
