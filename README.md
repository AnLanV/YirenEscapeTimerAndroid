# 异人之下计时助手 — Android 原生版（YirenEscapeTimerAndroid）

纯原创 **Kotlin 多模块工程（`:core` 纯 JVM + `:app` Android 10+ 原生界面）**，无任何输入注入、无无障碍服务、无需 Shizuku 或 Root，仅在外部只读识别并显示对方脱身 **12.0s** 倒计时小悬浮窗。

## 立即下载

<p>
  <a href="https://github.com/AnLanV/YirenEscapeTimerAndroid/releases/download/v1.0.0/YirenEscapeTimer-android-v1.0.0.apk">
    <img src="https://img.shields.io/badge/%E7%82%B9%E5%87%BB%E4%B8%8B%E8%BD%BD-%E5%AE%89%E5%8D%93%E7%89%88%20(Android%2010%2B)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="点击下载安卓版" />
  </a>
</p>

| 平台 | 一键直链下载 | 版本与说明 | 全部版本 |
| :--- | :--- | :--- | :--- |
| **安卓版（Android 10+）** | [**点击下载安卓版（APK 安装包，约 9.6 MB）**](https://github.com/AnLanV/YirenEscapeTimerAndroid/releases/download/v1.0.0/YirenEscapeTimer-android-v1.0.0.apk) | `v1.0.0`，默认游戏内录 + 视觉融合 | [Releases 页面](https://github.com/AnLanV/YirenEscapeTimerAndroid/releases) |

## 核心特性

- **默认开启「游戏内录 + 视觉融合」**
  - **游戏内录**：Android 10+ `AudioPlaybackCapture`（16kHz 单声道），两级门控（RMS 静音跳过 + Log-Mel 模板匹配，`< 0.1ms`）。若设备或应用禁止内录或未授权录音，会自动降级为纯视觉双模态（体力 `-3` + 人物光效），依然可正常工作。
  - **列投影数格（右上角 5 格体力）**：自动适应不同屏幕纵横比与菱形间距，检测 `-3` 格骤降（过滤 `-1` 垫步、`-2` 强制取消）。
  - **脱身金光/白金残影检测**：非对称滑动基线差分爆发检测。
- **极简小悬浮窗**：圆角暗色胶囊——红橙色 **12.0s** 倒计时 + 进度条 → 归零变绿色 **「脱身好了」**。
  - 默认可自由拖动（带右上角「可拖动」提示），横/竖屏坐标分别记忆；
  - 双击悬浮窗、取消勾选「允许自由移动悬浮窗」或在通知栏点「锁定穿透」即可一键开启触控穿透；
  - 内置全屏半透明 **5 格体力校准框**，适配各类全面屏/挖孔屏。
- **省电设计**：`VirtualDisplay` 硬件缩放到短边 ≤ 720px，节流 ~28 FPS，静音期跳过 FFT 计算。

## 安装与使用

1. 点击上方 [**点击下载安卓版**](https://github.com/AnLanV/YirenEscapeTimerAndroid/releases/download/v1.0.0/YirenEscapeTimer-android-v1.0.0.apk)（或前往 [Releases 页面](https://github.com/AnLanV/YirenEscapeTimerAndroid/releases)）下载 `YirenEscapeTimer-android-v1.0.0.apk` 并安装到 Android 10+ 手机（或通过 `adb install -r YirenEscapeTimer-android-v1.0.0.apk`）。
2. 打开 **异人之下计时助手**，点击 **启动监测悬浮窗**：
   - 按引导允许 **「显示在其他应用上层」**（悬浮窗权限）；
   - 按引导允许 **录音权限**（用于 `AudioPlaybackCapture` 游戏内录）与 **通知权限**；
   - 点击系统录屏授权弹窗 **「立即开始」**（建议选「整个屏幕」）。
3. **全面屏/挖孔屏首次校准**：进入游戏训练场或对局，点击 **校准5格体力**，将青色框和 5 个金黄菱形拖放到右上角 5 格体力上，点击 **保存校准**。
4. 拖动悬浮窗到顺眼位置后，**双击悬浮窗** 或在下拉通知栏点击 **锁定穿透** 即可避免误触。

## 目录结构

```text
YirenEscapeTimerAndroid/
├── core/   # 纯 Kotlin JVM 引擎（列投影数格 / 光效检测 / RMS+Mel 音效匹配 / 融合状态机 + 单元测试）
└── app/    # Android 10+ 原生服务、MediaProjection 采帧、AudioPlaybackCapture、悬浮窗与校准 UI
```

## 构建与离线验证

需要 **JDK 17** 与 **Android SDK（API 34）**：

```powershell
# 运行核心引擎测试（克隆仓库后无需额外视频样本即可运行音效与防误触测试）
.\gradlew.bat :core:test
# 编译 Release APK
.\gradlew.bat :app:assembleRelease
```
