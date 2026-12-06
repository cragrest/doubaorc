# 构建

从源码打出一个能装的 APK，以及这台机器上实际用过的环境。

## 产物

```
dist/doubao-remote-0.2.2.apk
```

应用 ID `com.windrest.doubaorc`，versionName `0.2.2`，versionCode 19，minSdk 26，targetSdk 35，release 已签名，约 4.1 MB。

## 环境

```
JDK        Temurin 17
Gradle     8.9
AGP        8.6.0
Kotlin     1.9.22
compileSdk 35
minSdk     26
```

## 命令

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk

/path/to/gradle-8.9/bin/gradle assembleRelease --no-daemon
```

产物落在 `app/build/outputs/apk/release/app-release.apk`。

签名信息全部从 `local.properties` 读，这个文件已被忽略：

```properties
sdk.dir=/path/to/android-sdk
RELEASE_STORE_FILE=keystore/agent-bridge.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=agentbridge
RELEASE_KEY_PASSWORD=...
```

`keystore/` 整个目录不入库。这份 keystore 丢了，以后就没法覆盖升级同一个应用，只能卸载重装。当前证书是自签的（`CN=FTXie, O=AgentBridge, C=CN`，RSA 2048），只用于个人侧载。

没有 keystore 也能出包：

```bash
./gradlew assembleDebug
```

## 侧载

```bash
adb install -r dist/doubao-remote-0.2.2.apk
```

装完还要手动做两步，App 不会替你完成：开关无障碍、关掉电池优化。步骤见 [安装教程.md](安装教程.md)。

## 版本号

`versionCode` 只能加不能减。降到比手机上已装的版本低，安装器会当作降级直接拒绝，覆盖安装失败。

改了 `applicationId` 等于造了一个新应用，和旧版本互不相干，无法覆盖升级。

## 未验证的部分

- 编译通过不等于真机行为正确。手势下发、节点树抓取、截图在具体机型上没有跑遍。
- Android 14 / 15 上 `FOREGROUND_SERVICE_SPECIAL_USE` 的声明是否符合各厂商额外限制，未验证。
- 副屏的输入注入受 ROM 限制，`input -d` 在部分机型不生效。
- 通道 key 明文存在 SharedPreferences 里，个人自用可接受，多人共用一台设备需换成加密存储。
