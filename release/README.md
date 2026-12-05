# 发布与「点击更新」

App 里「设置 → 关于 → 版本更新 → 检查更新」只做一件事：下载并解析一个静态 JSON，
比较 `versionCode` 后，下载 APK、校验 SHA-256、交给系统安装器。

整个流程只在你点按钮时联网，不上传任何数据。

---

## 1. 每次发新版要做的事

1. 改 `app/build.gradle.kts` 里的 `versionCode`（必须递增）和 `versionName`。
2. 编译出 APK。
3. 计算 APK 的 SHA-256。
4. 上传 APK 到 GitHub Release 或 Cloudflare Pages。
5. 更新 `update.json`，让里面的版本号和下载地址指向新包。
6. 把 `update.json` 传上去。

`update.json` 格式：

```json
{
  "versionCode": 25,
  "versionName": "1.4.2",
  "apkUrl": "https://example.com/DolphinRange-v1.4.2.apk",
  "sha256": "64 位小写十六进制",
  "sizeBytes": 11535702,
  "notes": "1. 这个版本改了什么\n2. 用换行分隔"
}
```

- `versionCode` 必须比已安装的大，App 才会提示更新。
- `apkUrl` 必须是 `https://`（本机调试除外）。
- `sha256` 必须和 APK 完全一致；不一致时 App 会删除文件并报「校验失败」。
- `sizeBytes` 写 0 表示不校验大小。

---

## 2. 方案 A：Cloudflare Pages（推荐，全部自己掌控）

1. Cloudflare Dashboard → Workers & Pages → Create → Pages → Upload assets。
2. 新建项目，名字随意，例如 `dolphin`。
3. 上传两个文件：
   - `DolphinRange-v1.4.1.apk`
   - `update.json`
4. 部署后得到 `https://dolphin.pages.dev`，可以绑定你的域名（Custom domains）。
5. 把 App 里 `UpdateChecker.MANIFEST_URL` 改成
   `https://你的域名/update.json`，重新编译一次。

之后每次发版只替换这两个文件，App 不用再改。

> Pages 单文件上限 25 MB，当前 APK 约 11.5 MB，没问题。

---

## 3. 方案 B：GitHub Releases + Cloudflare 只放 JSON

1. 新建仓库（建议公开，Release 资源不需要登录就能下载）。
2. 打 tag 并上传 APK 到 Release，例如：
   `https://github.com/用户名/仓库/releases/download/v1.4.1/DolphinRange-v1.4.1.apk`
   或用永久指向最新版的：
   `https://github.com/用户名/仓库/releases/latest/download/DolphinRange.apk`
3. `update.json` 里的 `apkUrl` 填 Release 地址。
4. `update.json` 仍放 Cloudflare Pages（或 GitHub Pages）。

GitHub 的 Release 下载地址会 302 跳转，App 已允许重定向。

---

## 4. 车上第一次安装

Android 8 起，App 安装别的 App 需要用户授权一次：

1. 点「安装」后如果跳到系统设置，打开「允许来自此来源」。
2. 返回 App，再点一次「安装」。
3. 系统弹出「是否更新此应用」，确认即可。

这个授权只需要做一次，之后每次更新直接弹安装器。

---

## 5. 安全上的取舍

- 只接受 `https://`，防止半路被替换成别的包。
- 下载后强制校验 SHA-256，校验失败直接删除。
- 清单里不包含任何用户标识，请求也不带任何车辆数据。
- 不做后台自动检查，不轮询，只有点按钮才联网。
