# 发布与「点击更新」（GitHub）

App 里「设置 → 关于 → 版本更新 → 检查更新」只做一件事：拉一份静态 JSON，
比较 `versionCode` 后下载 APK、校验 SHA-256、交给系统安装器。
整个流程只在点按钮时联网，不上传任何数据。

## 地址

| 用途 | 地址 |
| --- | --- |
| 版本清单（主） | `https://raw.githubusercontent.com/ChinaSyy/DolphinRange/main/release/site/update.json` |
| 版本清单（备用） | `https://ghfast.top/` + 主地址、`https://gh-proxy.com/` + 主地址、jsDelivr |
| APK | 每次发版的 GitHub Release 资源（下载失败自动走上面两个代理） |

App 里写死的是清单地址列表（`UpdateChecker.MANIFEST_URLS`），按顺序尝试，
第一个失败就换下一个；以后发版不用改代码，只更新 JSON 和 Release。

国内车机经常连不上 `raw.githubusercontent.com`（表现就是「检查更新超时」），
所以默认会退回 `ghfast.top` / `gh-proxy.com` 代理，这两个都失败才报错，
并且会提示是超时、域名解析不了还是连不上。

## 每次发版的步骤

0. **先在对话里征得用户同意**，再执行第 5 步之后的推送和 Release 上传；
   编译器、APK、本地清单可以先准备好，不要自动 push。
1. 改 `app/build.gradle.kts` 的 `versionCode`（必须递增）和 `versionName`。
2. 编译：`.\gradlew.bat assembleDebug`。
3. 把 `app/build/outputs/apk/debug/app-debug.apk` 复制成
   `release/site/DolphinRange-v<版本>.apk`，删掉旧版本的包。
4. 算 SHA-256 和文件大小。
5. 在 GitHub 建 Release（tag `v<版本>`），把 APK 传上去。
6. 改 `release/site/update.json`，指向新 Release。
7. 提交并推送 `main`。

GitHub Release 的下载地址格式固定：

```
https://github.com/ChinaSyy/DolphinRange/releases/download/v1.4.2/DolphinRange-v1.4.2.apk
```

## update.json 格式

```json
{
  "versionCode": 25,
  "versionName": "1.4.2",
  "apkUrl": "https://github.com/ChinaSyy/DolphinRange/releases/download/v1.4.2/DolphinRange-v1.4.2.apk",
  "sha256": "64 位小写十六进制",
  "sizeBytes": 12146183,
  "notes": "1. 这个版本改了什么\n2. 用换行分隔"
}
```

- `versionCode` 必须比已安装的大，App 才会提示更新。
- `apkUrl` 必须是 `https://`（本机调试除外）。
- `sha256` 必须和 APK 完全一致，不一致时 App 会删除文件并报「校验失败」。
- `sizeBytes` 写 0 表示不校验大小。

`raw.githubusercontent.com` 走 CDN，`main` 分支持续缓存约 5 分钟；
`ghfast.top` / `gh-proxy.com` 自己还有一层缓存，推送后可能再晚几分钟才更新。
所以发版后过几分钟再点「检查更新」，看到旧版本号属正常，等一会儿重试即可。
（不要让同一个版本号反复替换 APK——换了包就一定要升 `versionCode`，
否则缓存窗口里可能读到旧的 SHA，下载会卡在「文件大小不一致」。）

## 车上第一次安装

Android 8 起，App 安装别的 App 需要用户授权一次：

1. 点「安装」后如果跳到系统设置，打开「允许来自此来源」。
2. 返回 App，再点一次「安装」。
3. 系统弹出「是否更新此应用」，确认即可。

## 安全上的取舍

- 只接受 `https://`，防止半路被替换成别的包。
- 下载后强制校验 SHA-256，校验失败直接删除。
- 清单里不包含任何用户标识，请求也不带任何车辆数据。
- 不做后台自动检查，不轮询，只有点按钮才联网。
