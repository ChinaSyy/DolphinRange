# 车机数据获取调研（2026-12）

目标：搞清楚「车况助手 1.5.6」这类 App 是怎么从比亚迪 DiLink 车机拿到 SOC、续航、车速、电耗的，
判断「海豚续航」能否复用同一条路。

结论先写在前面：

1. **车况助手不是读 OBD，也不是读公开 API。** 它运行在车机上，直接调用车机系统里的
   `android.hardware.bydauto.*`（比亚迪车机 SDK）。
2. **它确实需要 `BYDAUTO_*` 签名权限**，而它自己的 APK 就是用比亚迪内部证书签的
   （和 `/system/framework/AutoPermission/AutoPermission.apk` 同一张证书）。
3. **普通第三方 App 也有办法读**：不需要伪造签名，只要把 `Context` 包一层，
   骗过 SDK 在客户端做的 `enforceCallingOrSelfPermission` 检查，再反射调用真实的
   framework 实现。社区已经在 DiLink（Android 9 / sdk 28）上实测读到真实 SOC、
   空调温度、车速。
4. 因此对「海豚续航」最现实的路线是：**做一个车机端采集小 APK**，读完后通过
   Wi‑Fi / 蓝牙把数据发给手机端；OBD 作为不挑车的备用方案。

---

## 1. 车况助手 1.5.6 的调用链

参考仓库：

- <https://github.com/tonysmith1sme/Car-Staus-Helper>
- 镜像：<https://gitee.com/ljwzz/car-staus-helper>
- 比亚迪智慧平台：<https://oip.byd.com/>
- SDK 文档：<https://oip.byd.com/uploads/20220822/a00e8d77e99c59cac9e1d8368c871705.pdf>

### 1.1 SDK 只参与编译，不打进 APK

`app/build.gradle`：

```gradle
// 只参与编译，不打包进 apk
compileOnly project(path: ':byd_sdk_33')
```

真正运行时，`android.hardware.bydauto.*` 由车机系统的 framework 提供。
所以 APK 里没有 SDK 的 40 MB 代码，也不会和车机版本冲突。

### 1.2 启动时拿 11 个设备单例并注册监听

`MainActivity.onCreate` 里对 bodywork / statistic / speed / energy / engine / ac /
gearbox / charging / tyre / setting / instrument 逐个：

```java
BYDAutoStatisticDevice device = BYDAutoStatisticDevice.getInstance(this);
device.registerListener(listener);
```

监听器负责「有变化就推」，启动时还会主动把所有 getter 调一遍，
把当前值灌进 UI（否则要等到下一次变化才有数）。

### 1.3 关键字段与 API

设备型号常量（`BYDAutoConstants`）：

| 设备 | deviceType |
| --- | --- |
| AC | 1000 |
| BODYWORK | 1001 |
| INSTRUMENT | 1007 |
| CHARGING | 1009 |
| ENGINE | 1012 |
| SPEED | 1013 |
| STATISTIC | 1014 |

「海豚续航」最需要的字段：

| 数据 | 调用 | 说明 |
| --- | --- | --- |
| SOC | `BYDAutoStatisticDevice.getElecPercentageValue()` | double，0–100 |
| 表显续航 | `getElecDrivingRangeValue()` | int，km，上限 511 |
| 瞬时电耗 | `getInstantElecConValue()` | double |
| 最近一段电耗 | `getLastElecConPHMValue()` | double，kWh/100km |
| 累计平均电耗 | `getTotalElecConPHMValue()` | double |
| 累计耗电 | `getTotalElecConValue()` | double，kWh |
| 行驶时间 | `getDrivingTimeValue()` | double |
| 总里程 / 纯电里程 | `getTotalMileageValue()` / `getEVMileageValue()` | int，km |
| 车速 | `BYDAutoSpeedDevice.getCurrentSpeed()` | double，km/h |
| 电机功率 | `BYDAutoEngineDevice.getEnginePower()` | int |
| 电机转速 | `getEngineSpeed()` | int；海豚上常见哨兵值 8191 |
| 空调设定温度 | `BYDAutoAcDevice.getTemprature(area)` | int，℃；area：`AC_TEMPERATURE_MAIN`=1 主驾、`AC_TEMPERATURE_MAIN_DEPUTY`=0 副驾、`AC_TEMPERATURE_OUT`=4 车外 |
| 车外温度 | `BYDAutoAcDevice.getTemprature(AC_TEMPERATURE_OUT)` | 4；有效范围约 -40~50℃，本 App 用作环境温度 |
| 空调开关 | `getAcStartState()` | on/off |
| 风量 / 模式 / 内外循环 | `getAcWindLevel()` / `getAcControlMode()` / `getAcCycleMode()` | |
| 充电功率 | `BYDAutoChargingDevice.getChargingPower()` | 充电时才有意义 |
| 外接充电电量 | `BYDAutoInstrumentDevice.getExternalChargingPower()` | double |
| 充满剩余时间 | 原始 FID `1146093592`（小时）/ `1146093600`（分钟） | 设备 `DEV_CHARGING`=1009 |
| 充电枪状态 | 原始 FID `876609586` | 1 未连接，2/3/4 已连接 |
| 四轮胎压 | `BYDAutoTyreDevice.getTyrePressureValue(area)` | 单位 kPa；部分车型只有报警没有数值，四个值都落在 50–500 才显示 |

胎压区域常量：`TYRE_COMMAND_AREA_LEFT_FRONT`、`RIGHT_FRONT`、`LEFT_REAR`、`RIGHT_REAR`。
12V 蓄电池只有 `BYDAutoBodyworkDevice.getBatteryVoltageLevel()` 这种等级值，没有实际电压，暂不使用。

电池温度没有 typed getter，车况助手走的是原始 FID：

```java
int raw = get(BYDAutoFeatureIds.STATISTIC_AVERAGE_BATTERY_TEMP); // 偏移 -40
```

### 1.4 没有 typed getter 时，直接反射原始 FID

`BYDDeviceHelper` / `BYDAutoStatisticDeviceHelper` 的核心：

```java
Class<?> clz = Class.forName("android.hardware.bydauto.AbsBYDAutoDevice");
Method get = clz.getDeclaredMethod("get", int.class, int.class);
get.setAccessible(true);
int value = (int) get.invoke(device, deviceType, featureId);
```

这条通道被用来：

- 读电池平均/最高/最低温度；
- 读电机转速（`0x14400012`，以及 GB 冗余 FID `0x10D00008`）；
- 绕过 typed getter 里的权限检查（见下一节）。

### 1.5 刷新策略

- 主要靠 `registerListener` 的回调，变化时刷新；
- 启动时主动 poll 一次，避免「要等变化」；
- 电机转速这类没有可靠 typed getter 的字段，在车速回调里顺带读原始 FID；
- 无效值约定：`65535`、`-10011`、`8191`、`0xFFFFFFFF` 等都要当「无数据」。

---

## 2. 权限与签名：它为什么能读

### 2.1 权限是 signature 级

车机里：

```text
permission: android.permission.BYDAUTO_ENGINE_GET
package:    com.byd.auto.permission
protectionLevel: signature
```

定义这些权限的是 `/system/framework/AutoPermission/AutoPermission.apk`。
普通 App 在 manifest 里声明也拿不到，安装时会被直接忽略。

### 2.2 车况助手用的是比亚迪内部证书

社区实测（issue #188）：

```text
AutoPermission.apk:
  DN: EMAILADDRESS=987654326@byd.com, O=比亚迪汽车工业有限公司, OU=ITCENTER_H_TEST, CN=987654326
  SHA-256: 0c9b09179f1fc8944b3c9fc6af5d41ffd2400e78d1bea566fd806f189f60ce6f

carstatushelper.apk:
  同一张证书，同一 SHA-256
```

也就是说：**车况助手不是「破解」了权限，而是它本身就是比亚迪内部测试证书签的**。
`dumpsys package` 里它的 `BYDAUTO_*` 权限全部 `granted=true`。
这条路对普通开发者不开放（拿不到私钥）。

### 2.3 但权限检查只在客户端

社区另一个项目（TripLogger）发现：SDK 的 typed getter 大致是：

```java
public double getElecPercentageValue() {
    mContext.enforceCallingOrSelfPermission(STATISTIC_GET_PERM, null);
    return super.get(1014, FID);
}
```

检查发生在 **App 进程里的 SDK 存根**，不是车机服务端。
于是把传入的 `Context` 换成 `ContextWrapper`，覆写：

```java
@Override public int checkPermission(String perm, int pid, int uid) {
    if (perm != null && perm.startsWith("android.permission.BYDAUTO_")) return GRANTED;
    return super.checkPermission(perm, pid, uid);
}

@Override public void enforceCallingOrSelfPermission(String perm, String msg) {
    if (perm != null && perm.startsWith("android.permission.BYDAUTO_")) return;
    super.enforceCallingOrSelfPermission(perm, msg);
}
```

再把 wrapper 传给 `BYDAutoXxxDevice.getInstance(ctx)`，typed getter 就能过。
`AbsBYDAutoDevice.get(deviceType, fid)` 本身只做 binder 转发，
`BYDAutoManagerService` 在实测的 ROM 上没有二次校验 uid。

### 2.4 社区实测结果（DiLink，sdk=28）

2026-11-29 的一次实车探针（debug 签名、普通安装）：

```text
[BydProbe] statistic soc=ok:82.0
[BydProbe] ac temp(area=1)=ok:18
[BydProbe] raw[ctl]=ok:18
[BydProbe] speed raw=ok:0.0
[BydProbe] energy mode=ok:6
[BydProbe] raw[1012]=ok:8191
[BydProbe] verdict=no-data ... anchored=true
```

- SOC、空调温度与车机显示一致 → **数据是真的**；
- 电机转速 `8191` 是该车型的无效哨兵值，不是权限失败；
- `permReal=DENIED` 但 `checkCallingOrSelf=GRANTED`，说明确实绕过了客户端检查；
- 同一辆车上 `raw get(int,int)` 一度报 `NoSuchMethodException`，
  后来确认要用 `getDeclaredMethod` + `setAccessible(true)`，并且要处理
  不同 ROM 上方法签名/可见性差异。

> 风险：这是「利用实现细节」，不是官方支持。不同 DiLink 版本、不同车型、
> 甚至同车型的不同 OTA，都可能改服务端校验或方法可见性。必须实车验证。

---

## 3. 其他几条路，为什么不如车机 SDK

| 路线 | 能拿到什么 | 问题 |
| --- | --- | --- |
| OBD‑II + ELM327 | 标准 PID：车速、SOC（部分车型）、电池温度、电压；厂家 PID 可更深 | 海豚 2021 的 BMS 自定义 PID 需要实车试；现有 `ObdSource` 还没有 7E7 头、ISO‑TP 多帧重组，直接发 `221FFC1` 大概率失败 |
| 车机内部数据库 | BYDMate 读 `/storage/emulated/0/energydata/EC_database.db`，有行程 km / kWh | 只有累计/行程数据，**没有实时 SOC/车速**；实时还要 DiPars/autoservice + ADB |
| 车机广播 | 已有 CAN 解码 App 发广播时可用 | 原厂 DiLink 不会发；后装大屏才常见 |
| 比亚迪云 API | 远程 SOC、位置、充电状态 | 非实时、需要账号/签名、稳定性和合规性都不可控 |
| **车机 BYD SDK** | **SOC、表显续航、瞬时/累计电耗、车速、功率、温度、空调状态** | 需要装到车机上；依赖未公开实现；需要实车验证 |

对「动态续航预估」来说，车机 SDK 是唯一能同时拿到
**SOC + 表显续航 + 瞬时电耗 + 车速 + 空调** 的路线，信息量远超 OBD。

---

## 4. 对「海豚续航」的建议架构

### 方案 A（推荐）：车机采集端 + 手机端

```text
DiLink 车机                              手机
┌──────────────────────────┐            ┌──────────────────────────┐
│ 海豚续航·车机采集端       │  Wi‑Fi/TCP │ 海豚续航（现有 App）      │
│  - ContextWrapper 绕过    │ ─────────> │  - RangeEngine 预测       │
│  - 反射 BYD SDK           │  1 Hz JSON │  - 仪表盘 / 行程 / 设置   │
│  - 只读，不写车控         │            │  - Demo/手动/OBD 兜底     │
└──────────────────────────┘            └──────────────────────────┘
```

- 采集端是一个很小的 APK（可以是一个新 module，也可以独立工程），
  不依赖 BYD 签名，不需要 root；
- 通过车机热点 + TCP，或蓝牙 SPP，把 JSON 发给手机；
- 手机端已有 `BROADCAST` 数据源，可以扩展成 `HTTP` / `TCP` 数据源；
- 车机端只读，绝不调用 `setAc*` / `set*` 等写接口，避免影响行车。

### 方案 B：直接把「海豚续航」装到车机上

- 现有 Compose UI 已适配横屏，可直接跑；
- 不用做跨设备传输，延迟最低；
- 但车机性能/分辨率/Android 版本参差，且手机端就用不上了。

### 方案 C：OBD 兜底

- 适合不想动车机、或车机版本太新被堵死的情况；
- 需要补 `ObdSource` 的 `ATSH7E7`、`ATFCSH7E7`、`ATFCSD300000`、`ATFCSM1`、
  ISO‑TP 多帧拼接；
- 海豚 2021 的 SOC PID 必须实车确认（`221FFC1` 是 2023–2025 海豚/Atto 3 的已知值）。

---

## 5. 实车验证清单

在写采集端之前，最好先在车上确认：

1. 车机系统版本：设置 → 关于 → Android 版本 / DiLink 版本；
2. 能否安装第三方 APK（U 盘 / 浏览器下载）；
3. 车机是否能开 Wi‑Fi 热点，手机能否连上；
4. 车辆是 301 km 还是 405 km 版本（电池容量 30.7 / 44.9 kWh）；
5. 车机桌面是否有「车况助手」类 App 已装（可直接对照它的显示值）。

采集端第一版只做「探针」：

- 显示 SOC、表显续航、车速、瞬时电耗、电池温度、空调温度；
- 显示每个字段的原始返回值/异常；
- 一键广播/开 TCP 服务；
- 不写任何车控接口。

跑通后再把字段接进 `RangeEngine`。

---

## 6. 参考链接

- 车况助手源码：<https://github.com/tonysmith1sme/Car-Staus-Helper>
- 车况助手镜像：<https://gitee.com/ljwzz/car-staus-helper>
- 车况助手 1.5.6 逆向记录：<https://github.com/ID-VerNe/dilink-auto-android/issues/277>
- 签名权限与 ContextWrapper 实测：<https://github.com/ID-VerNe/dilink-auto-android/issues/188>
- 比亚迪智慧平台：<https://oip.byd.com/>
- BYD SDK 文档：<https://oip.byd.com/uploads/20220822/a00e8d77e99c59cac9e1d8368c871705.pdf>
