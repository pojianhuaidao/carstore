# -*- coding: utf-8 -*-
"""把已提取的真实图标并入 assets/icons，并把真实包名/版本/图标写回 apps.json"""
import os, json, shutil, sys
from pyaxmlparser import APK

CACHE = r"D:\project\CarStore\_apk_cache"
ICONS = os.path.join(CACHE, "icons")
ASSETS = r"D:\project\CarStore\app\src\main\assets"
ICON_DIR = os.path.join(ASSETS, "icons")
APPS_JSON = os.path.join(ASSETS, "apps.json")

# index -> apk 文件名（None 表示未下载到）
MAP = {
    0: "p01_com_autonavi_amapauto.apk",
    1: "p02_com_autonavi_amapauto.apk",
    2: "p03_com_baidu_naviauto.apk",
    3: "p04_com_mojoxing_light.apk",
    4: "p05_com_pojianhuaidao_hc.apk",
    5: "p06_com_miauto_app.apk",
    6: "p07_com_shihab_diplay.apk",
    7: "p08_com_carlink_app.apk",
    8: "p09_com_tencent_qqmusiccar.apk",
    9: "p10_com_tencent_qqmusictv.apk",
    10: "p11_cn_kuwo_kwmusiccar.apk",
    11: None,
    12: "p13_com_kugou_android_auto.apk",
    13: "p14_com_netease_cloudmusic.apk",
    14: "p15_cmccwm_mobilemusic.apk",
    15: "p16_com_ximalaya_ting_android.apk",
    16: "p17_com_bilibili_app_in.apk",
    17: "p18_com_bilibili_tv.apk",
    18: "p19_icarcarplayandroidau.apk",
    19: "p20_hypercar.apk",
    20: "p21_cn_toside_music_mobile.apk",
    21: "p22_tv.apk",
    22: "p23_app.apk",
    23: "p24_app.apk",
    24: "p25_com_ss_android_ugc_aweme.apk",
}

os.makedirs(ICON_DIR, exist_ok=True)
d = json.load(open(APPS_JSON, encoding="utf-8"))
apps = d["apps"]
# 补 versionCode 字段支持
report = []
icon_of = {}
for idx, apkf in MAP.items():
    if not apkf:
        report.append((idx, apps[idx]["name"], "-", "-", "NO_APK"))
        continue
    full = os.path.join(CACHE, apkf)
    a = APK(full)
    pkg = a.package
    ver = a.version_name
    vcode = a.version_code
    src_icon = os.path.join(ICONS, apkf[:-4] + ".png")
    if not os.path.exists(src_icon):
        report.append((idx, apps[idx]["name"], pkg, ver, "NO_ICON"))
        continue
    dst = os.path.join(ICON_DIR, pkg + ".png")
    if not os.path.exists(dst):
        shutil.copyfile(src_icon, dst)
    e = apps[idx]
    e["packageName"] = pkg
    e["versionName"] = ver
    if vcode:
        e["versionCode"] = int(vcode)
    e["iconAsset"] = pkg + ".png"
    icon_of[idx] = pkg + ".png"
    report.append((idx, apps[idx]["name"], pkg, ver, "OK"))

# 酷我极简版沿用同品牌图标
for idx in (11,):
    src = icon_of.get(10)
    if src:
        apps[idx]["iconAsset"] = src
        if not apps[idx].get("packageName"):
            apps[idx]["packageName"] = apps[10].get("packageName", "")

d["manifestVersion"] = "1.4.0"
json.dump(d, open(APPS_JSON, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
for r in report:
    print(r)
print("icons in assets:", len(os.listdir(ICON_DIR)))
