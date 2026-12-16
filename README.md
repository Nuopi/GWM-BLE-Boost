# GWM 蓝牙加速

适用于长城汽车 Android 客户端的非官方 Xposed 模块。[下载最新 APK](https://github.com/Nuopi/GWM-BLE-Boost/releases/latest)

## v1.3.2 完整版

- 优先使用长城汽车主进程回传的框架标识，显示「已加载 Vector」或「已加载 LSPosed」。未收到标识时，按可启动的独立管理器显示。仅检测到管理器不能证明模块已加载。
- 两个管理器同时存在且框架未确定时可手动选择。寄生模式或隐藏管理器没有可用的独立启动入口时，请通过框架通知或快捷方式打开。
- 新装或从 v1.3.1 及更早版本升级时，胶囊 Tab 和竖栏均默认关闭。手动开启后两者互斥。请先重启长城汽车，待模块显示已连接再修改设置，重启长城汽车使布局生效。
- Android 12 模拟器使用测试应用和模拟回传验证了管理器识别、选择、启动与开关状态，尚未在真实框架上验证。

### 蓝牙与启动兼容性

- Android 12 及以上分别检查蓝牙扫描和连接权限，点击「扫一次」时申请缺少的权限，允许后自动继续。权限状态可点击进入应用设置。Android 8–11 沿用定位授权流程。
- 模块手动扫描不推断地理位置，Android 12 及以上使用 neverForLocation，系统可能过滤部分 BLE 广播。详见 [Android 蓝牙权限说明](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)。
- 只在 com.gwm.fusion 主进程初始化一次，跳过 pushcore 等子进程。首次进入前台时启动重试线程，隔离扫描诊断与延迟导航栏更新异常。

### 保留功能

- 恢复状态面板、蓝牙扫描、连接诊断和日志工具。
- 支持直连、前台重试、蓝牙判死，可调整扫描时长、重试间隔、接管延迟和连接超时。
- 支持宽屏胶囊 Tab、宽度调整和竖向导航栏。
- 保留自动和手动更新检测。若只需要直连，可选择 [v1.2 精简版](https://github.com/Nuopi/GWM-BLE-Boost/releases/tag/v1.2)。

模块将部分 connectGatt 调用的 autoConnect 从 true 改为 false，并接管部分蓝牙回调。实际表现受车辆距离、手机系统和客户端版本影响。附近的 GWM 广播可能来自其他车辆，扫描结果不能证明自己的车已连接。

## 安装

1. 下载 GWM-BLE-Boost.apk 安装，可覆盖发布版 v1.2、v1.3 和 v1.3.1。需要 Android 8.0 以上和支持 Xposed API 93 的框架。
2. 在 Vector 或 LSPosed 启用模块，作用域只选长城汽车（com.gwm.fusion）。
3. 强行停止长城汽车后重新打开，再进模块查看连接情况。若闪退或连接异常，请在框架中停用模块并重启长城汽车。请保留备用车钥匙。

Android 12 模拟器已验证 v1.3 覆盖升级、拒绝并重新授权、扫描流程与控制面板显示。尚未在 vivo、OPPO Find X9 Pro 搭配长城汽车 2.2.5 或实车上验证。现有启动日志未包含崩溃堆栈，无法确认 OPPO 闪退根因。

## 权限、日志与更新

若系统已允许附近设备但仍拒绝扫描，请记录模块显示的两项权限状态、系统版本和错误提示。日志桥无响应时模块会尝试用 su 读取日志，重启应用、导出和清理日志等操作也会调用 su。请按需授权。日志可能包含蓝牙地址和设备名称，导出后请妥善保管，分享前请脱敏。

打开模块页时每 24 小时最多自动查询一次 GitHub Releases，也可手动检查。更新请求不包含车辆数据、账号或日志。发现新版后点击按钮前往发布页下载安装。

## 构建

使用 JDK 17、Android SDK Platform 34、Build Tools 34.0.0 和 zip。设置 ANDROID_HOME 后执行：

```sh
bash build.sh
```

产物位于 build/GWM-BLE-Boost.apk。默认每次创建临时调试签名，不能覆盖发布版。需要固定签名时，通过环境变量 KEYSTORE、KS_PASS 和可选的 KEY_PASS 指定单密钥签名库及密码。请将签名库放在仓库外。Xposed API 桩类仅供编译，不打包进 APK。

发布时递增 AndroidManifest.xml 的 versionCode 和 versionName，使用相同签名构建，创建与版本名对应的正式 Release（如 v1.2 或 v1.2.1）并附上 APK。分支项目请将 ModuleActivity.java 的 REPO 改为自己的仓库。

## 许可

[MIT](LICENSE)。不包含长城汽车客户端、车辆数据或签名密钥。
