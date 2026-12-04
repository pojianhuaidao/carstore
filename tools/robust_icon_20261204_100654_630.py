# -*- coding: utf-8 -*-
"""按 launcher 图标语义评分重提取，输出统一 192px PNG"""
import os, re, json, zipfile, io, subprocess
from PIL import Image

ROOT = r"D:\project\CarStore"
CACHE = os.path.join(ROOT, "_apk_cache")
ICONDIR = os.path.join(CACHE, "icons")
AAPT = r"D:\project\rea-main\tools\android-sdk\build-tools\35.0.0\aapt.exe"
os.makedirs(ICONDIR, exist_ok=True)

BAD = re.compile(r"(foreground|background|monochrome|splash|banner|notify|notification|"
                 r"shortcut|widget|ad_|_ad|screenshot|guide|default_|placeholder|"
                 r"ic_launcher_round|_round\.)", re.I)
GOOD = re.compile(r"(ic_launcher|app_icon|ic_app|launcher_icon|icon_app)", re.I)
MAYBE = re.compile(r"(logo|appicon|icon)", re.I)


def badging(apk):
    try:
        out = subprocess.run([AAPT, "dump", "badging", apk], capture_output=True, timeout=240)
        return out.stdout.decode("utf-8", "ignore")
    except Exception:
        return ""


def img_info(zf, n):
    try:
        data = zf.read(n)
        im = Image.open(io.BytesIO(data))
        w, h = im.size
        return w * h, w, h, data
    except Exception:
        return 0, 0, 0, None


def score(n, w, h):
    s = 0.0
    if GOOD.search(n): s += 6
    elif MAYBE.search(n): s += 2
    if re.search(r"mipmap", n, re.I): s += 3
    elif re.search(r"drawable", n, re.I): s += 1
    if BAD.search(n): s -= 8
    if h:
        r = w / float(h)
        if abs(r - 1.0) <= 0.06: s += 3
        elif abs(r - 1.0) <= 0.2: s += 1
        else: s -= 3
    return s


def choose(apk, txt):
    zf = zipfile.ZipFile(apk)
    names = [n for n in zf.namelist() if re.search(r"\.(png|webp)$", n, re.I)
             and re.search(r"^res/", n)]
    decl = re.findall(r"application-icon-\d+:'([^']+)'", txt)
    decl_set = set(decl)
    best = None
    for n in names:
        area, w, h, data = img_info(zf, n)
        if area < 36 * 36:
            continue
        sc = score(n, w, h)
        if n in decl_set:
            sc += 5
        if BAD.search(n):
            continue
        # 面积做次级权重：同等语义下取更大图
        key = (sc, min(area, 512 * 512))
        if best is None or key > best[0]:
            best = (key, n, w, h, data)
    return best


def main():
    metas = []
    for apk in sorted(os.listdir(CACHE)):
        if not apk.endswith(".apk"):
            continue
        full = os.path.join(CACHE, apk)
        txt = badging(full)
        pkg = re.search(r"package: name='([^']*)'", txt)
        ver = re.search(r"versionName='([^']*)'", txt)
        label = re.search(r"application: label='([^']*)'", txt)
        pkg = pkg.group(1) if pkg else ""
        ver = ver.group(1) if ver else ""
        label = label.group(1) if label else ""
        out_png = os.path.join(ICONDIR, apk[:-4] + ".png")
        b = choose(full, txt)
        if b:
            _, n, w, h, data = b
            im = Image.open(io.BytesIO(data)).convert("RGBA")
            side = max(im.size)
            if side > 192:
                im = im.resize((int(im.size[0] * 192.0 / side), int(im.size[1] * 192.0 / side)),
                               Image.LANCZOS)
            im.save(out_png, "PNG")
            print("%s | %s | %s | %s | %dx%d" % (apk, pkg, ver, n, w, h))
        else:
            out_png = ""
            print("%s | %s | %s | NONE" % (apk, pkg, ver))
        metas.append({"apk": full, "file": apk, "pkg": pkg, "versionName": ver,
                      "label": label, "icon": out_png, "iconInner": b[1] if b else ""})
    json.dump(metas, open(os.path.join(CACHE, "apk_meta.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
