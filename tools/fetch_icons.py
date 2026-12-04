# -*- coding: utf-8 -*-
"""后台下载清单 APK -> 提取真实包名/版本/launcher 图标"""
import json, os, re, sys, subprocess, zipfile, io, time
import urllib.request, urllib.error

ROOT = r"D:\project\CarStore"
CACHE = os.path.join(ROOT, "_apk_cache")
ICONDIR = os.path.join(CACHE, "icons")
AAPT = r"D:\project\rea-main\tools\android-sdk\build-tools\35.0.0\aapt.exe"
UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36"}

os.makedirs(CACHE, exist_ok=True)
os.makedirs(ICONDIR, exist_ok=True)
LOG = open(os.path.join(CACHE, "fetch.log"), "a", encoding="utf-8", buffering=1)


def log(msg):
    line = "[%s] %s" % (time.strftime("%H:%M:%S"), msg)
    print(line)
    LOG.write(line + "\n")


def http_get(url, timeout=60, limit=None):
    req = urllib.request.Request(url, headers=UA)
    return urllib.request.urlopen(req, timeout=timeout)


def dig(obj, path):
    cur = obj
    for part in re.findall(r"[^.\[\]]+|\[\d+\]", path):
        if part.startswith("["):
            idx = int(part[1:-1])
            cur = cur[idx] if isinstance(cur, list) and len(cur) > idx else None
        else:
            cur = cur.get(part) if isinstance(cur, dict) else None
        if cur is None:
            return None
    return cur


def resolve_url(app):
    """返回 (direct_url, api_version)"""
    src = app.get("url") or ""
    rurl = app.get("resolveUrl")
    rtype = app.get("resolveType")
    regex = app.get("resolveRegex") or ""
    ver = ""
    if rurl and rtype == "json":
        try:
            raw = http_get(rurl).read().decode("utf-8", "ignore")
            data = json.loads(raw)
            ver = str(dig(data, app.get("resolveVersionPath") or "") or "")
            if regex:
                assets = data.get("assets") or []
                for a in assets:
                    u = a.get("browser_download_url") or ""
                    if re.search(regex, u):
                        return u, ver
            u = dig(data, app.get("resolvePath") or "")
            if u:
                return u, ver
        except Exception as e:
            log("  resolve json fail: %s" % e)
    if rurl and rtype == "html":
        try:
            html = http_get(rurl).read().decode("utf-8", "ignore")
            cands = re.findall(r'https?://[^"\'\\\s<>]+\.apk[^"\'\\\s<>]*', html)
            if regex:
                for c in cands:
                    if re.search(regex, c):
                        return c, ver
            if cands:
                return cands[0], ver
        except Exception as e:
            log("  resolve html fail: %s" % e)
    return src, ver


def _dl_once(url, dest, max_secs=200):
    tmp = dest + ".part"
    t0 = time.time()
    try:
        r = http_get(url, timeout=45)
        got = 0
        with open(tmp, "wb") as f:
            while True:
                chunk = r.read(262144)
                if not chunk:
                    break
                f.write(chunk)
                got += len(chunk)
                if time.time() - t0 > max_secs:
                    raise RuntimeError("timeout %ds, %d bytes" % (max_secs, got))
        if got < 200000:
            raise RuntimeError("too small %d" % got)
        os.replace(tmp, dest)
        log("  downloaded %.1f MB in %ds" % (got / 1048576.0, time.time() - t0))
        return True
    except Exception as e:
        log("  attempt fail: %s" % e)
        return False


def download(url, dest):
    if os.path.exists(dest) and os.path.getsize(dest) > 200000:
        return True
    cands = [url]
    if "github.com" in url or "githubusercontent" in url:
        for m in ("https://ghfast.top/", "https://gh-proxy.com/", "https://ghproxy.net/"):
            cands.append(m + url)
    for i, u in enumerate(cands):
        if i:
            log("  retry via mirror: %s" % u[:60])
        if _dl_once(u, dest):
            return True
    return False


def badging(apk):
    try:
        out = subprocess.run([AAPT, "dump", "badging", apk], capture_output=True, timeout=120)
        return out.stdout.decode("utf-8", "ignore")
    except Exception as e:
        log("  aapt fail: %s" % e)
        return ""


def pick_icon(apk, txt):
    """返回 (zip内部路径 or None, 说明)"""
    icons = re.findall(r"application-icon-\d+:'([^']+)'", txt)
    zf = zipfile.ZipFile(apk)
    names = zf.namelist()
    def density(p):
        for k, v in (("xxxhdpi", 6), ("xxhdpi", 5), ("xhdpi", 4), ("hdpi", 3), ("mdpi", 2), ("anydpi", 1)):
            if k in p:
                return v
        return 0
    imgs = sorted(set(p for p in icons if re.search(r"\.(png|webp|jpg)$", p, re.I)),
                  key=density, reverse=True)
    if imgs:
        return imgs[0], "badging-img"
    pngs = sorted([p for p in icons if p.lower().endswith(".png")], key=density, reverse=True)
    if pngs:
        return pngs[0], "badging-png"
    # adaptive xml -> 取其中引用的图片
    xmls = [p for p in icons if p.lower().endswith(".xml")]
    for x in xmls:
        try:
            blob = zf.read(x)
            refs = re.findall(rb"res/[\w\-/\.]+\.(?:png|webp)", blob)
            refs = [r.decode() for r in refs if b".png" in r or b".webp" in r]
            refs = sorted(set(refs), key=density, reverse=True)
            if refs:
                return refs[0], "adaptive:" + x
        except Exception:
            pass
    # 兜底：全部 res 里找 launcher/icon 图
    cands = [p for p in names if re.search(r"res/[\w\-/]*/?(ic_launcher|icon|logo|app_icon)[\w\-\./]*\.(png|webp)$", p, re.I)]
    cands = sorted(set(cands), key=density, reverse=True)
    if cands:
        return cands[0], "fallback"
    return None, "none"


def save_icon(apk, inner, out_png, dpi=192):
    import struct
    zf = zipfile.ZipFile(apk)
    raw = zf.read(inner)
    with open(out_png, "wb") as f:
        f.write(raw)
    return out_png


def main():
    d = json.load(open(os.path.join(ROOT, "app", "src", "main", "assets", "apps.json"), encoding="utf-8"))
    results = []
    keys = sys.argv[1:]
    for i, app in enumerate(d["apps"], 1):
        name = app["name"]
        if keys and not any(k in name or k in (app.get("packageName") or "") for k in keys):
            continue
        log("=== [%d/%d] %s" % (i, len(d["apps"]), name))
        url, apiver = resolve_url(app)
        if not url:
            log("  no url"); results.append({"name": name, "error": "no url"}); continue
        log("  url: %s" % url[:120])
        slug = app.get("packageName") or re.sub(r"[^a-z0-9]", "", name.lower())[:20] or "app"
        slug = re.sub(r"[^A-Za-z0-9_]", "_", slug)
        safe = "p%02d_%s" % (i, slug)
        apk = os.path.join(CACHE, safe + ".apk")
        if not download(url, apk):
            results.append({"name": name, "url": url, "error": "download"}); continue
        txt = badging(apk)
        pkg = re.search(r"package: name='([^']*)'", txt)
        vname = re.search(r"versionName='([^']*)'", txt)
        pkg = pkg.group(1) if pkg else ""
        vname = vname.group(1) if vname else ""
        inner, how = pick_icon(apk, txt)
        icon_out = ""
        if inner:
            icon_out = os.path.join(ICONDIR, safe + ".png")
            try:
                save_icon(apk, inner, icon_out)
            except Exception as e:
                log("  icon save fail: %s" % e); icon_out = ""
        log("  pkg=%s ver=%s icon=%s (%s)" % (pkg, vname, inner, how))
        results.append({"name": name, "listPkg": app.get("packageName", ""), "pkg": pkg,
                        "versionName": vname, "apiVersion": apiver, "icon": icon_out,
                        "iconInner": inner, "how": how, "apk": apk})
    out = os.path.join(CACHE, "extract.json")
    old = []
    if os.path.exists(out):
        try: old = json.load(open(out, encoding="utf-8"))
        except: old = []
    keys = {(r.get("name"), r.get("pkg")) for r in results}
    merged = results + [r for r in old if (r.get("name"), r.get("pkg")) not in keys]
    json.dump(merged, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    log("DONE %d entries -> %s" % (len(merged), out))


if __name__ == "__main__":
    main()
