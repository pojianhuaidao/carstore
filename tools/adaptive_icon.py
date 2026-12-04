# -*- coding: utf-8 -*-
"""解析 adaptive icon xml（含资源混淆），合成 192px 图标"""
import os, re, io, sys, zipfile, logging
from PIL import Image
from androguard.core.apk import APK
from androguard.core.axml import AXMLPrinter

CACHE = r"D:\project\CarStore\_apk_cache"
ICON = os.path.join(CACHE, "icons")


def res_files(a, resid):
    """resid -> [(config, path)]"""
    out = []
    try:
        arsc = a.get_android_resources()
        for cfg, item in arsc.get_res_configs(resid):
            if isinstance(item, tuple) and len(item) > 1:
                val = item[1]
            else:
                val = item
            if isinstance(val, str) and re.search(r"\.(png|webp|jpg)$", val, re.I):
                out.append((str(cfg), val))
    except Exception as e:
        print("  arsc err", e)
    return out


def build(apk_path, out_png):
    a = APK(apk_path)
    zf = zipfile.ZipFile(apk_path)
    iconPath = a.get_app_icon()
    if not iconPath:
        print("no icon attr"); return None
    if not iconPath.lower().endswith(".xml"):
        im = Image.open(io.BytesIO(zf.read(iconPath))).convert("RGBA")
        return im
    xml = AXMLPrinter(zf.read(iconPath)).get_xml().decode("utf-8", "ignore")
    ids = re.findall(r"@?(?:0x)?((?:7[fF])[0-9a-fA-F]{6})", xml)
    layers = []
    for rid in ids:
        files = res_files(a, int(rid, 16))
        if not files:
            continue
        files.sort(key=lambda t: len(t[1]), reverse=True)
        p = files[0][1]
        if p not in zf.namelist():
            continue
        try:
            layers.append(Image.open(io.BytesIO(zf.read(p))).convert("RGBA"))
            print("  layer", rid, p, layers[-1].size)
        except Exception as e:
            print("  layer fail", p, e)
    if not layers:
        return None
    base = max(layers, key=lambda i: i.size[0] * i.size[1]).size[0]
    canvas = Image.new("RGBA", (base, base), (0, 0, 0, 0))
    for l in layers:
        if l.size != (base, base):
            l = l.resize((base, base), Image.LANCZOS)
        canvas = Image.alpha_composite(canvas, l)
    return canvas


def main():
    for f in sorted(os.listdir(CACHE)):
        if not f.endswith(".apk"):
            continue
        if len(sys.argv) > 1 and not any(t in f for t in sys.argv[1:]):
            continue
        print("==", f)
        try:
            im = build(os.path.join(CACHE, f), None)
        except Exception as e:
            print("  ERR", e); continue
        if im is None:
            print("  NONE"); continue
        side = max(im.size)
        if side > 192:
            im = im.resize((192 * im.size[0] // side, 192 * im.size[1] // side), Image.LANCZOS)
        out = os.path.join(ICON, f[:-4] + ".png")
        im.save(out, "PNG")
        print("  saved", out, im.size)


if __name__ == "__main__":
    main()
