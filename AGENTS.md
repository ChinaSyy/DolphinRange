# 海豚续航（DolphinRange）项目规则

## 发版必须先在对话里征求同意

**不要自动推送、不要自动建 GitHub Release、不要自动改线上 `update.json`。**

每次发版固定分成两段：

1. **先做本地部分**：改版本号 → 编译 → 模拟器/本地自测 → 把 APK 放到
   `默认项目/DolphinRange-v<版本>.apk`、`release/site/`、桌面 `DolphinTest/`，
   并在本地 git 提交。`release/site/update.json`、`index.html` 等对外清单先别改，
   等确认发布时和 Release 一起改，避免清单指向还不存在的下载地址。
2. **然后停下来问用户**：「是否现在推送并发布 v<版本>？」得到同意后再
   `git push` + 建 Release + 上传 APK + 确认线上清单。

用户不同意时，最多保留本地 APK 和改动，不对外发布。

（历史版本 1.5.2 / 1.5.3 是之前默认自动发布的，规则从本文件起生效。）

## 其它固定约定

- 包名 `com.dolphin.range`；电池容量固定 44.9 kWh，SOH 只用来算可用容量。
- 只读取车辆数据，绝不写车/控制车辆；车辆数据不联网、不上传。
- 测试和升级一律覆盖安装，**禁止卸载**（用户的历史数据卸载即丢失）。
- APK 放「当前对话的项目目录」，不放桌面；桌面 `DolphinTest/` 只同步最新版。
- 构建：`$env:JAVA_HOME="F:\AndroidStudio\jbr"`，再用
  `C:\Users\kaomianjin\.gradle\wrapper\dists\gradle-8.14.3-all\10utluxaxniiv4wxiphsi49nj\gradle-8.14.3\bin\gradle.bat -p <项目> assembleDebug`。
- 读 `update.json` 有约 5 分钟 CDN 缓存；同版本号不要替换 APK，必须升 `versionCode`。
