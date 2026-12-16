# GWM 蓝牙加速

适用于长城汽车 Android 客户端的非官方 Xposed 模块。仅在 com.gwm.fusion 主进程内，将常用 BluetoothDevice.connectGatt 重载的 autoConnect 从 true 改为 false，尝试立即连接。保留原始回调，不接管扫描、重试或界面。实际连接表现取决于设备、距离和客户端版本。

## 安装

1. 从 [Releases](https://github.com/Nuopi/GWM-BLE-Boost/releases/latest) 下载 GWM-BLE-Boost.apk 并安装。需要 Android 8.0 以上和支持 Xposed API 93 的框架。
2. 在 Vector 或 LSPosed 启用模块，作用域仅勾选长城汽车。无需授予模块超级用户权限。
3. 强行停止长城汽车后重新打开。若闪退或连接异常，停用模块并重启长城汽车。直连可能影响离线后自动重连。请保留备用车钥匙。

尚未确认 OPPO Find X9 Pro 搭配长城汽车 2.2.5 的真机兼容性。请勿在 Issue 中公开车架号、蓝牙地址或账号信息。

## 更新和隐私

打开模块页时每 24 小时最多自动检查一次，也可手动检查。模块通过 HTTPS 查询 GitHub Releases 的最新正式版本，GitHub 可见常规网络请求信息。请求不包含车辆数据、账号或日志。发现新版后点击按钮前往发布页，自行选择下载安装。

## 构建

使用 JDK 17、Android SDK Platform 34、Build Tools 34.0.0 和 zip。设置 ANDROID_HOME 后执行：

```sh
bash build.sh
```

产物位于 build/GWM-BLE-Boost.apk。默认每次创建临时调试签名，不能覆盖发布版。需要固定签名时，通过环境变量 KEYSTORE、KS_PASS 和可选的 KEY_PASS 指定单密钥签名库及密码。请将签名库放在仓库外。Xposed API 桩类仅供编译，不打包进 APK。

发布时递增 AndroidManifest.xml 的 versionCode 和 versionName，使用相同签名构建，创建与版本名对应的正式 Release（如 v1.2 或 v1.2.1）并附上 APK。分支项目请将 ModuleActivity.java 的 REPO 改为自己的仓库。

## 许可

[MIT](LICENSE)。不包含长城汽车客户端、车辆数据或签名密钥。
