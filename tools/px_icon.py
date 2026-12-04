# -*- coding: utf-8 -*-
"""pyaxmlparser 精确取 launcher icon（支持 adaptive xml）"""
import os, re, io, sys, zipfile
from PIL import Image
from pyaxmlparser import APK

CACHE = r"D:\project\CarStore\_apk_cache"
ICON = os.path.join(CACHE, "icons")


def density(p):
    for k, v in (("xxxhdpi", 7), ("xxhdpi", 6), ("xhdpi", 5), ("hdpi", 4), ("mdpi", 3), ("ldpi", 2)):
        if k in p:
            return v
    return 0


def pick(a, zf, path):
    names = zf.namelist()
    if path in names:
        return path
    # 同名不同 density 目录
    base = os.path.basename(path)
    cands = [n for n in names if os.path.basename(n) == base]
    if cands:
        cands.sort(key=density, reverse=True)
        return cands[0]
    return None


def main():
    for f in sorted(os.listdir(CACHE)):
        if not f.endswith(".apk"):
            continue
        if len(sys.argv) > 1 and not any(t in f for t in sys.argv[1:]):
            continue
        full = os.path.join(CACHE, f)
        try:
            a = APK(full)
            pkg, ver = a.package, a.version_name
            ic = a.get_app_icon()
        except Exception as e:
            print(f, "ERR", e); continue
        zf = zipfile.ZipFile(full)
        layers = []
        how = ""
        if ic and ic.lower().endswith(".xml"):
            names = zf.namelist()
            fg = [n for n in names if re.search(r"ic_launcher_foreground[\w\-\.]*\.(png|webp)$", n, re.I)]
            if fg:
                fg.sort(key=lambda p: -Image.open(io.BytesIO(zf.read(p))).size[0])
                layers.append(("fg", fg[0])); how = "adaptive-fg"
            bg = [n for n in names if re.search(r"ic_launcher_background[\w\-\.]*\.(png|webp)$", n, re.I)]
            if bg:
                bg.sort(key=lambda p: -Image.open(io.BytesIO(zf.read(p))).size[0])
                layers.append(("bg", bg[0]))
        elif ic:
            p = pick(a, zf, ic)
            if p:
                layers.append(("raw", p)); how = "direct"
        if not layers:
            print("%s | %s | %s | NONE" % (f, pkg, ver)); continue
        imgs = [(k, Image.open(io.BytesIO(zf.read(p))).convert("RGBA")) for k, p in layers]
        base = max(i.size[0] for _, i in imgs)
        canvas = Image.new("RGBA", (base, base), (255, 255, 255, 255))
        if any(k == "fg" for k, _ in imgs):
            for k, i in imgs:
                if k == "bg":
                    i = i.resize((base, base), Image.LANCZOS)
                    canvas.alpha_composite(i)
            for k, i in imgs:
                if k == "fg":
                    canvas.alpha_composite(i.resize((base, base), Image.LANCZOS))
            out_im = canvas.convert("RGB")
        else:
            out_im = imgs[0][1]
        side = max(out_im.size)
        if side > 192:
            out_im = out_im.resize((192 * out_im.size[0] // side, 192 * out_im.size[1] // side), Image.LANCZOS)
        out = os.path.join(ICON, f[:-4] + ".png")
        out_im.save(out, "PNG")
        print("%s | %s | %s | %s | %s | %s" % (f, pkg, ver, layers, how, out_im.size))


if __name__ == "__main__":
    main()
