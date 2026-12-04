---
AIGC:
    Label: "1"
    ContentProducer: 001191440300708461136T1XGW3
    ProduceID: 67425aee6b41b6be2f991b4754092804_6ba26f48eef411f1961f525400f8a581
    ReservedCode1: VZRvCAtNthxujEVg3xirjGbhlKmINeUzKjNUuEyBOsNmwLdOcaaZby98tuCEUIE634gECrlxZciQ9KKSJdD5YJ2s6pNWNGWBUPeprOqQv6B/QYlO0D/ijtJcvDDCK37firEzvtfx4O98Kxc2KL+uWEv4mZse4akI2KQyRSpB3V6K0VWelhtWoIuRPQM=
    ContentPropagator: 001191440300708461136T1XGW3
    PropagateID: 67425aee6b41b6be2f991b4754092804_6ba26f48eef411f1961f525400f8a581
    ReservedCode2: VZRvCAtNthxujEVg3xirjGbhlKmINeUzKjNUuEyBOsNmwLdOcaaZby98tuCEUIE634gECrlxZciQ9KKSJdD5YJ2s6pNWNGWBUPeprOqQv6B/QYlO0D/ijtJcvDDCK37firEzvtfx4O98Kxc2KL+uWEv4mZse4akI2KQyRSpB3V6K0VWelhtWoIuRPQM=
---



# CarStore 车机应用商店

自研框架的车机端应用商店。

- 包名：`com.carstore.market`
- 版本：1.2.0（versionCode 3）
- minSdk 23 / targetSdk 34 / compileSdk 36
- 仅打包 `arm64-v8a`（`ndk.abiFilters 'arm64-v8a'`）。当前工程为纯 Java、无 native so，
  后续加入 so 依赖时也只会产出 v8a
- 工程位置：`D:\project\CarStore`

## 一、界面与分辨率适配

- 强制横屏（`sensorLandscape`），适配 1024x600、1280x720、1280x480、1920x720 等车机屏
- 左侧分类栏宽度 = 屏幕宽度 × 21%，并夹在 `168dp ~ 30%屏宽` 之间
- 右侧网格列数按可用宽度动态计算：最小卡片宽 196dp，列数限制 2~5 列，随屏幕自动变化
- `values-sw600dp` 放大了图标、文字、按钮与间距，大屏车机不会显得空旷
- 点击/长按均有按下态；下载中按钮显示百分比，完成后变为「安装」，已安装变为「打开」

## 二、应用清单如何增加、删除

清单是纯 JSON，三种来源按优先级加载：

| 优先级 | 来源 | 路径 | 用途 |
|---|---|---|---|
| 1 | 外部可编辑文件 | `/sdcard/Android/data/com.carstore.market/files/apps.json` | 车机上直接增删应用 |
| 2 | 在线清单缓存 | 应用内部 `files/apps_remote.json` | 从 `manifestUrl` 拉取后缓存 |
| 3 | 内置清单 | APK 内 `assets/apps.json` | 出厂默认内容 |

获取可编辑文件最方便的方式：**长按右上角刷新按钮**，会内置清单一键写成外部 `apps.json`，再用文件管理器或
`adb pull` 取回编辑，保存后点一下刷新按钮即生效（无需重装 APK）。

### 清单字段

```json
{
  "title": "车机应用商店",
  "manifestVersion": "1.0.0",
  "manifestUrl": "",
  "categories": [
    { "id": "all", "name": "全部应用", "icon": "all" },
    { "id": "navi", "name": "导航出行", "icon": "navi" },
    { "id": "media", "name": "影音娱乐", "icon": "media" },
    { "id": "carlink", "name": "车机互联", "icon": "carlink" },
    { "id": "tool", "name": "实用工具", "icon": "tool" },
    { "id": "life", "name": "生活服务", "icon": "life" },
    { "id": "other", "name": "其他", "icon": "other" }
  ],
  "apps": [
    {
      "name": "高德地图车机版",
      "packageName": "com.autonavi.amapauto",
      "category": "navi",
      "version": "9.5.0",
      "versionCode": 950,
      "summary": "一句话简介",
      "size": "148 MB",
      "iconUrl": "https://.../icon.png",
      "url": "https://.../xxx.apk",
      "homepage": "https://auto.amap.com/download/",
      "resolveUrl": "https://auto.amap.com/download/",
      "resolveType": "html",
      "resolveRegex": "",
      "resolvePath": "",
      "resolveVersionPath": ""
    }
  ]
}
```

- `url` 以 `.apk` 结尾（直链）→ 按钮为「下载」，走系统 DownloadManager 下载后调起安装
- `url` 是网页且没有 `resolveUrl` → 按钮为「前往」，直接用浏览器打开官方下载页
- `resolveUrl` 配置后（可与 `url` 同时存在）→ 按钮统一为「下载」，下载前实时解析官方最新直链，详见第三章
- `iconUrl` 留空时自动用应用名首字生成图标，填了在线图标地址则异步加载
- 新增分类：往 `categories` 里加一条，`icon` 取值 `all/media/navi/carlink/tool/life/other`，未知值回落到「其他」图标
- `manifestUrl` 填一个在线 JSON 地址后，点刷新会优先拉取远程清单并缓存，适合以后做服务端下发

## 三、下载地址动态解析（resolveUrl）

商店不再依赖写死的 APK 地址：条目只要配上 `resolveUrl`，每次点下载都会到官方渠道实时解析最新直链后再交给
`DownloadManager`。老清单没有这些字段时一切照旧，完全向后兼容。

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `resolveUrl` | string | 否 | 解析入口：官方下载页 URL 或官方接口 URL，配上即启用动态解析 |
| `resolveType` | string | 否 | `html`（默认）抓官方页面找 `.apk` 链接；`json` 按路径从官方接口取值。留空时按 URL 自动推断（`.json`、含 `/api/` 视为 json） |
| `resolveRegex` | string | 否 | `html` 模式的自定义 apk 链接正则，支持捕获组（取第 1 组），留空用内置规则 |
| `resolvePath` | string | 否 | `json` 模式的取值路径，如 `data.url`、`data.list[0].url`，留空默认 `data.url` |
| `resolveVersionPath` | string | 否 | `json` 模式的版本号取值路径，如 `data.version`，可留空 |

### html 模式示例（官方下载页）

```json
{
  "name": "酷狗音乐",
  "packageName": "com.kugou.android",
  "category": "media",
  "url": "https://www.kugou.com/download/",
  "homepage": "https://www.kugou.com/",
  "resolveUrl": "https://www.kugou.com/download/",
  "resolveType": "html",
  "resolveRegex": ""
}
```

### json 模式示例（官方版本接口）

```json
{
  "name": "示例应用",
  "packageName": "com.example.app",
  "category": "tool",
  "url": "",
  "homepage": "https://www.example.com/",
  "resolveUrl": "https://api.example.com/app/latest?pkg=com.example.app",
  "resolveType": "json",
  "resolvePath": "data.url",
  "resolveVersionPath": "data.version"
}
```

接口返回 `{"code":0,"data":{"version":"3.2.1","url":"https://dl.example.com/app-3.2.1.apk"}}` 时，
`resolvePath` 取到直链，`resolveVersionPath` 顺带取到 `3.2.1`。

### 解析规则与限制

- 同步方法，只在后台线程调用；失败返回 `null`，不抛异常给界面
- `html` 模式：先 GET 页面，用正则找 `.apk` 链接；页面里找不到时解析页面内 `<script src>`，
  抓 JS 后再找，脚本最多 12 个、单文件最多 3MB
- `json` 模式：GET 接口后按 `resolvePath` 取值；该路径取不到时在响应 JSON 里兜底搜索第一个 `.apk` 地址
- 统一处理 gzip 响应、`\/` 与 `\u002F` 转义、`//` 与相对路径补全、10 秒连接/读取超时、移动端 UA
- 下载点击流程：显示「正在获取 xx 官方最新地址…」→ 后台解析 → 成功则用解析结果下载；
  失败回退到条目原有 `url`（若为 `.apk` 直链）；仍不可用则打开 `homepage`

## 四、已内置应用与下载来源

清单当前共 25 个应用（导航 4 / 影音 12 / 车机互联 6 / 工具 3），全部为第三方应用，下载来源均为官方渠道：

| 应用 | 链接类型 |
|---|---|
| 高德地图车机版 9.5.0 / 9.1.0（32 位兼容） | 官方 APK 直链（mapdownload.autonavi.com） |
| QQ音乐车载版 / 车载 TV 版 | 官方 APK 直链（dldir1.qq.com） |
| 酷狗音乐车载版、网易云音乐车载版、喜马拉雅、哔哩哔哩 | 官方下载页动态解析（html 模式） |
| 百度地图车机版、酷我音乐车载公版 / 极简版 | 官网动态解析，解析不到自动打开官方下载页 |
| HiCar / MiAuto / DiPlay / CarLink / iCar / HyperCar | GitHub Release 直链（含镜像加速） |
| 洛雪音乐（自建） | GitHub Release 动态解析，`resolveRegex` 锁定 arm64-v8a 包 |

需要把某个页面入口换成直链时，直接把 `url` 改成官方 APK 地址即可，界面会自动把按钮切换成「下载」；
如果官方直链会随版本变化（带时间戳或版本号），改用 `resolveUrl` 让它每次下载前实时解析，见第三章。

## 五、构建

```bat
set JAVA_HOME=D:\project\rea-main\tools\jdk17
set ANDROID_HOME=D:\project\rea-main\tools\android-sdk
set GRADLE_USER_HOME=D:\gradle_home2
D:\project\_gradle_dist\gradle-8.13\bin\gradle.bat -p D:\project\CarStore assembleRelease --offline
```

产物：`app\build\outputs\apk\release\app-release.apk`

> 说明：本机 `C:\Users\Tech\.gradle` 缓存目录存在锁文件损坏，构建统一使用 `D:\gradle_home2` 作为
> Gradle 用户目录；`gradle.properties` 里已把 aapt2 指向本地 SDK，避免联网卡住。

## 六、签名

- keystore：`app/keystore/carstore.jks`，alias `carstore`，密码 `carstore2026`
- release / debug 共用该签名，方便直接在车机上覆盖安装迭代

## 七、车机互联软件（GitHub Release 直链）

车机互联分类除百度 CarLife+ 外，新增 4 个开源互联端，全部使用 GitHub Release 固定直链：

| 应用 | 包名 | 版本 | 直链仓库 |
|---|---|---|---|
| HiCar 车机接收端（自建） | com.pojianhuaidao.hc | 0.3.5 | pojianhuaidao/openHC |
| MiAuto 车联（ICCOA） | com.miauto.app | 0.1.3 | PiggyBackBayonet/MiAuto |
| DiPlay 车联（CarPlay） | com.shihab.diplay | 0.2.22 | shihabal3amri/DiPlay |
| CarLink 车联（CarPlay + Android Auto） | com.carlink.app | 1.0.18 | F-e-n-y-x/CarLink |

GitHub 在国内直连经常超时，因此所有 `github.com` / `raw.githubusercontent.com` / `api.github.com`
请求都会自动改写为加速通道，见第八章。

## 八、GitHub 镜像加速

`GithubMirror` 负责把 GitHub 链接改写成候选列表（按顺序尝试）：

| 顺序 | 通道 | 说明 |
|---|---|---|
| 1 | `https://ghfast.top/<原始URL>` | 实测可用（206 分片下载正常） |
| 2 | `https://gh-proxy.com/<原始URL>` | 实测可用 |
| 3 | `https://ghfile.geekertao.top/<原始URL>` | 实测可用 |
| 4 | 原始 `github.com` | 全部镜像失败时兜底 |

- 下载层 `DownloadCenter.start(entry, url)` 会先展开候选列表，入队第一条；
- 任一条下载失败（`STATE_FAILED`）后，主界面 800ms 轮询会调用 `retryNextMirror()`
  自动切到下一条通道重试，全部失败才显示「重试」按钮；
- 检查更新用的 `api.github.com` 同样走镜像（官方 API 优先，失败后 gh-proxy / ghfast）。

实测（`curl -r 0-2047`）：HiCar / MiAuto / DiPlay / CarLink 四个直链经 `ghfast.top` 均返回 `206`，分片 2048 字节。

## 九、关于页、检查更新与自动检查

- 入口：主界面右上角 ⓘ 图标（刷新按钮右侧），打开 `AboutActivity`
- 展示：当前版本号、项目地址 <https://github.com/pojianhuaidao/carstore>（可点击跳转、可长按复制）
- **检查更新**：请求 `https://api.github.com/repos/pojianhuaidao/carstore/releases/latest`，
  比较 release tag 与本地 `versionName`，有新版直接显示可点击下载（自动走加速通道）
- **启动时自动检查更新**：开关持久化在 `SharedPreferences("carstore_settings", auto_check_update)`，
  打开后每次启动静默检查，间隔 12 小时，发现新版用 Toast 提示，不打扰使用

## 十、远程出包（固定签名）

`.github/workflows/android-release.yml`：

- 触发：push tag `v*`（自动发布 Release）、push `main`（只出 artifact）、手动 `workflow_dispatch`
- 签名固定：仓库内 `app/keystore/carstore.jks` 与本地完全一致，CI 出包可直接覆盖安装；
  如需替换密钥，在仓库 Secrets 配置 `CARSTORE_KEYSTORE_BASE64`（base64 编码的 jks）、
  `CARSTORE_STORE_PASSWORD`、`CARSTORE_KEY_ALIAS`、`CARSTORE_KEY_PASSWORD`，
  `app/build.gradle` 会优先读取这些环境变量，未配置时回落到仓库内默认值
- CI 会自动移除 `gradle.properties` 里本机 aapt2 绝对路径，避免非本机构建失败
- 产物命名：`CarStore-v<versionName>-arm64-v8a.apk`
- 当前固定签名指纹（SHA-256）：
  `28fd29f0dd794bb51b2c604b4d48892554af60a84e84bb2a3fef0206da98c294`
  （与 1.1.0 一致，升级可直接覆盖安装）

## 十一、1.4.0 变更

- 离线图标入库：后台下载清单内全部官方安装包（约 1.85GB，缓存于 `_apk_cache/`），用 `pyaxmlparser` 按 `resources.arsc` 精确解析 launcher icon（含 adaptive-icon 图层合成），提取 23 张 192px PNG 放入 `app/src/main/assets/icons/<包名>.png`，清单逐条写 `iconAsset`，未安装状态即可显示软件自带的真实图标
- 清单按真实 APK 校正包名与版本号：百度地图车机版 `com.baidu.naviauto`、酷我车载 `cn.kuwo.kwmusiccar`、网易云车载 `com.netease.cloudmusic.iot`、喜马拉雅车载 `com.ximalaya.ting.android.car`、哔哩哔哩 `tv.danmaku.bili`、哔哩哔哩TV `com.xiaodianshi.tv.yst`、iCar `com.yenole.icar`、HyperCar `io.github.hypercar`、迅雷TV `com.xunlei.downloadprovider.hd`、央视影音 `cn.cntvhd`、乐播投屏 `com.hpplay.happyplay.aw`、抖音 `com.ss.android.ugc.aweme.mobile`
- 新增 `tools/fetch_icons.py`（批量下载）、`tools/px_icon.py`（图标精确提取）、`tools/merge_icons.py`（入库回写清单）
- 酷我音乐车载极简版官方无独立下载入口，图标沿用公版
- 版本 1.4.0 / versionCode 5

## 十二、1.3.0 变更

- 新增应用详情页：列表点击卡片进入详情，显示图标、名称、版本（下载前实时探测官方最新版本号）、体积、包名、开发者、简介与来源，页内可直接下载 / 安装 / 打开
- 应用动作抽成 `AppActions`，列表页与详情页共用同一套下载、镜像、安装逻辑
- 图标改为优先使用软件自带图标：已安装应用直接读取；已下载的 APK 用 `PackageInfo.loadIcon` 解出 launcher 图标并缓存；取不到时用品牌渐变首字母徽标兜底
- 新增 `resolveRegex`：GitHub Release 多资产时按资产名正则精确取包，避免抓到错架构或非主包
- 下架微信（车机端不可用）
- 清单更新至 25 个应用：新增洛雪音乐（自建）、iCar、HyperCar、哔哩哔哩 TV 版、QQ音乐车载 TV 版、迅雷 TV 版、央视影音大屏版、乐播投屏、抖音等
- 失效静态直链（百度地图车机版、酷我音乐车载公版 / 极简版）改为官网动态解析，解析不到时直接打开官方下载页，不再报下载失败
- 无应用分类自动隐藏，新增搜索框
- 版本 1.3.0 / versionCode 4

## 十二、1.2.0 变更

- 修复左侧分类数量恒为 0：`NavAdapter` 改为随 `submit(model)` 同步模型引用，不再持有初始空模型
- 隐藏侧栏底部「清单：apps.json」提示（控件保留，`visibility=gone`），外部清单仍可长按刷新按钮导出
- 车机互联新增 HiCar（自建）/ MiAuto / DiPlay / CarLink 四个 Release 直链
- 新增 GitHub 镜像加速与下载失败自动切换通道
- 新增关于页：版本、项目地址、检查更新、启动自动检查更新开关
- 版本 1.2.0 / versionCode 3

## 十三、权限

- `INTERNET`、`ACCESS_NETWORK_STATE`：加载在线清单与图标、下载 APK
- `REQUEST_INSTALL_PACKAGES`：调起系统安装器
- 读写外部存储（仅旧系统需要）：下载目录与清单文件

首次安装 APK 时系统会要求「允许安装未知来源应用」，点允许即可。
*（内容由AI生成，仅供参考）*
*（内容由AI生成，仅供参考）*


## 十二、1.4.2 变更（2026-12-04）

- 咪咕音乐车机版升级为官方最新 **8.11.0 / versionCode 5470**。原 8.9.6 直链位于 `z85.198274.com`（第三方站点，非咪咕官方 CDN），已替换为咪咕官方分发域名：`https://d.musicapp.migu.cn/upload/fbpt_rsync_apps/local/signed/MobileMusic8110/MobileMusic8110_014000D_20261202141933798.apk`
- 官网（music.migu.cn）当前无独立车机版安装包，各第三方站点所称“车机版”实为同一包名 `cmccwm.mobilemusic` 的全量包。清单保留“咪咕音乐车机版”名称以便识别，summary 中注明来源为官网全量包（含 arm64-v8a）。
- 重新提取咪咕 launcher 图标（res/drawable-xxxhdpi-v4/logo.webp，512×512 → 192px PNG），覆盖 `assets/icons/cmccwm.mobilemusic.png`
- 清单 `manifestVersion` 升到 1.4.2，应用条数仍为 25
- 版本 1.4.2 / versionCode 7

### 1.4.1 变更

- 商店 launcher 图标采用 B 方案（蓝紫渐变 C 箭头），生成 mdpi / hdpi / xhdpi / xxhdpi / xxxhdpi 与 nodpi 512 全套 ic_launcher(_round).png
- 版本 1.4.1 / versionCode 6

## 十三、1.4.3 变更（2026-12-04）

- 百度地图车机版按官方 32 位 / 64 位分包拆成两条清单项，直链取自官网 carmap.baidu.com 当前有效字段 `AppApkUrl64` / `AppApkUrl32`：
  - 64 位（arm64-v8a）：`https://downpack.baidu.com/BaiduMapForAuto_AndroidPhone_x640001.apk`，160.6 MB
  - 32 位（armeabi-v7a）：`https://downpack.baidu.com/BaiduMapForAuto_AndroidPhone_x320001.apk`，148.8 MB
- 版本号按 APK 实测核准：`versionName 22.2.1` / `versionCode 1655`（此前 `version` 字段为“最新”，无明确版本）
- 两包同包名 `com.baidu.naviauto`、同图标（res/D21.png，两者 md5 一致），共用 `assets/icons/com.baidu.naviauto.png`
- 不再为其配置 `resolveUrl`：旧版官网 JS 仅残留已 403 的 `downapp.baidu.com/original_new/...` 链接，自动解析会命中失效地址，故改为静态官方直链 + 精确版本
- 清单 `manifestVersion` 升到 1.4.3，应用条数 26
- 版本 1.4.3 / versionCode 8

## 十三、CI 出包后流程（换电脑必看）

1. 提交并推送 `main`，打 tag 并推送：`git push origin main` → `git tag v1.4.2` → `git push origin v1.4.2`
2. GitHub Actions（`.github/workflows/android-release.yml`）自动构建：固定签名、仅 arm64-v8a、产物 `CarStore-v<version>-arm64-v8a.apk`，tag 触发时自动发布 Release
3. 出包后执行归档脚本，一步完成「拉 APK 到项目 output → aapt 校验 → 更新交接清单 → 同步归档」：
   ```powershell
   powershell -ExecutionPolicy Bypass -File tools\after_ci_release.ps1 -Tag v1.4.2
   ```
4. 产物落点：`D:\project\CarStore\output\CarStore-v<version>-arm64-v8a.apk`
5. 交接清单：`D:\project\CarStore\HANDOVER.md`（脚本每次自动追加一行版本记录）
6. 归档镜像：`D:\project\CarStore_Archive`（工程 + output + 移机说明.md，换电脑直接拷贝该目录）

> 远端无 `gh` CLI 时脚本走 GitHub REST API + Invoke-WebRequest，公开仓库无需登录凭证。
