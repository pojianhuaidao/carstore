# -*- coding: utf-8 -*-
"""补提取：对未取到图标的 APK 用像素尺寸策略挑最大 launcher 图"""
import os, re, json, zipfile, io, subprocess
from PIL import Image

ROOT = r"D:\project\CarStore"
CACHE = os.path.join(ROOT, "_apk_cache")
ICONDIR = os.path.join(CACHE, "icons")
AAPT = r"D:\project\rea-main\tools\android-sdk\build-tools\35.0.0\aapt.exe"
os.makedirs(ICONDIR, exist_ok=True)


def badging(apk):
    try:
        out = subprocess.run([AAPT, "dump", "badging", apk], capture_output=True, timeout=180)
        return out.stdout.decode("utf-8", "ignore")
    except Exception:
        return ""


def size_of(zf, name):
    try:
        with zf.open(name) as f:
            data = f.read()
        im = Image.open(io.BytesIO(data))
        return im.size[0] * im.size[1], im.size
    except Exception:
        return 0, (0, 0)


def pick(apk, txt):
    zf = zipfile.ZipFile(apk)
    icons = re.findall(r"application-icon-\d+:'([^']+)'", txt)
    order = []
    for p in icons:
        if p not in order:
            order.append(p)
    # 1) 直接的图片
    for p in order:
        if re.search(r"\.(png|webp|jpg)$", p, re.I) and p in zf.namelist():
            return p, "badging"
    # 2) adaptive xml -> 内嵌引用
    for p in order:
        if p.lower().endswith(".xml") and p in zf.namelist():
            blob = zf.read(p)
            refs = [r.decode() for r in re.findall(rb"res/[\w\-/\.]+\.(?:png|webp)", blob)]
            best, area = None, 0
            for r in set(refs):
                if r in zf.namelist():
                    a, _ = size_of(zf, r)
                    if a > area:
                        best, area = r, a
            if best:
                return best, "adaptive"
    # 3) 像素最大法
    names = [n for n in zf.namelist() if re.search(r"^res/.*\.(png|webp)$", n, re.I)]
    pref = [n for n in names if re.search(r"(launcher|app_icon|icon|logo|ic_)", n, re.I)]
    best, area = None, 0
    for n in (pref or names):
        a, _ = size_of(zf, n)
        if a > area:
            best, area = n, a
    if best and area >= 48 * 48:
        return best, "largest"
    return None, "none"


def main():
    res = {}
    ex = {}
    p = os.path.join(CACHE, "extract.json")
    if os.path.exists(p):
        for r in json.load(open(p, encoding="utf-8")):
            ex[r.get("apk")] = r
    for apk in sorted(os.listdir(CACHE)):
        if not apk.endswith(".apk"):
            continue
        full = os.path.join(CACHE, apk)
        out_png = os.path.join(ICONDIR, apk[:-4] + ".png")
        txt = badging(full)
        pkg = re.search(r"package: name='([^']*)'", txt)
        ver = re.search(r"versionName='([^']*)'", txt)
        pkg = pkg.group(1) if pkg else ""
        ver = ver.group(1) if ver else ""
        if os.path.exists(out_png) and os.path.getsize(out_png) > 500:
            inner = ex.get(full, {}).get("iconInner", "")
            how = "cached"
        else:
            inner, how = pick(full, txt)
            if inner:
                data = zipfile.ZipFile(full).read(inner)
                im = Image.open(io.BytesIO(data)).convert("RGBA")
                w, h = im.size
                side = max(w, h)
                if side > 192:
                    im = im.resize((int(w * 192.0 / side), int(h * 192.0 / side)), Image.LANCZOS)
                im.save(out_png, "PNG")
        size = ""
        if os.path.exists(out_png):
            size = "%dx%d" % Image.open(out_png).size
        print("%s | pkg=%s | ver=%s | %s | %s | %s" % (apk, pkg, ver, inner, how, size))
        res[full] = {"apk": full, "pkg": pkg, "versionName": ver, "iconInner": inner,
                     "icon": out_png if os.path.exists(out_png) else "", "how": how}
    json.dump(list(res.values()), open(os.path.join(CACHE, "apk_meta.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
