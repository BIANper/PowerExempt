# 耗电透视（PowerExempt）

在同一张表里对照 Android 应用的耗电量、后台活动和省电限制。比如想知道某个应用为什么能在熄屏后持续运行，可以先按熄屏耗电排序，再查看它的唤醒记录和豁免标签。

**版本 1.2** · 中文界面 · [更新说明](CHANGELOG.md) · [MIT 许可](LICENSE)

## 系统与设备

耗电透视适用于 **HyperOS 4**，使用 **18 Fold** 进行真机调试。安装至少需要 Android 12（API 31）。

在其他机型或系统版本上，统计数据的格式和可见字段可能不同。自启动、SmartPower、场景冻结和小米推送标签依赖 HyperOS 的相应系统服务。缺少标签不代表应用一定受限。

## 开始使用

1. [从源码构建](#从源码构建)并在自己的设备上安装测试包。
2. 打开应用前先启动 [Shizuku](https://github.com/RikkaApps/Shizuku)。首次连接时，确认授权请求来自耗电透视。Shizuku 未运行时，应用会尝试请求 root 权限。没有可信的授权环境时请取消请求。
3. 首页显示本轮统计的起点、整机耗电和应用列表。下拉刷新，点应用查看详情。时间线和进程记录在进入相应页面时才读取。

Shizuku 和 root 任选其一。两者都可用时优先使用 Shizuku。root 途径尚未在已取得 root 的真机上验证。

## 权限与隐私

应用清单声明了 `QUERY_ALL_PACKAGES`，用于将包名对应到应用名称和图标。系统统计由 Shizuku 服务或 root 进程读取。当前采集流程只查询数据，不改写省电设置。项目的主清单没有声明 `INTERNET`，代码中没有采集结果的上传功能。

**请谨慎分享截图和日志。** 应用列表、进程、通知渠道、闹钟和唤醒时间可能暴露使用习惯。报告问题时请用虚构的包名、编号和时间复现，详见[贡献指南](CONTRIBUTING.md)。

## 功能

- **概览**：统计从哪一刻、多少电量算起；已耗电量和它按屏幕、CPU、移动网络、蓝牙等分项的构成；已用时间里亮屏、熄屏各多久。
- **应用列表**：每个应用的耗电量、前台与后台的构成、唤醒与解冻次数、带的标签。可以按总耗电、后台、熄屏、唤醒次数或某个硬件分项排序，按标签筛选，按名称、包名或 UID 搜索。
- **其他维度**：同一份数据按硬件分项、按省电机制、按唤醒来源归拢着看，能点的行会回到应用列表。
- **应用详情**：关键数字和解读；耗电构成，以及移动网络耗电是按什么分到它头上的；统计期间的唤醒锁、流量与网络唤醒、后台作业、闹钟；它在各套机制下的状态；此刻的进程（含实际占用的内存）和服务，进程什么时候、怎么被拉起和结束，冻结记录。
- **时间线**：电量曲线，以及屏幕亮着、熄屏后 CPU 醒着的时段。点一段熄屏，只看这一段里 CPU 醒了多久、被什么叫醒。
- **系统概况**：亮屏与熄屏各用了多少电，熄屏的电分在休眠的哪个阶段，屏幕亮度和信号强度的分布。
- **说明**：各套省电机制之间的关系，以及每项数据、每个标签的含义和算法。

分析只做折算、排名和对照，陈述数字，不给“偏高”“建议关闭”这类结论：多少算多，各人的标准不一样。

## 标签

标签叫“机制·状态”，颜色表示它对省电的影响：

| 颜色 | 含义 | 示例 |
| --- | --- | --- |
| 红 | 强豁免：这套机制对该应用基本不起作用 | Doze·系统豁免、休眠·豁免 |
| 橙 | 一般豁免：只在某个范围内放开 | 自启动·允许、后台数据·豁免 |
| 灰 | 具备某种能力，不构成豁免 | 小米推送·已集成 |
| 绿 | 受限：比普通应用限制得更严 | 后台运行·受限、待机分组·受限 |

完整的标签列表、每个数字的来源和执行的全部命令见 [docs/data-sources.md](docs/data-sources.md)。

## 从源码构建

使用 JDK 17、Android SDK Platform 37 和 Build Tools 36.0.0。项目通过 Wrapper 使用 Gradle 9.6.0。工具版本要求见 [Android Gradle Plugin 9.5 兼容性说明](https://developer.android.com/build/releases/agp-9-5-0-release-notes)。首次构建需要下载 Gradle 和依赖。

在 Android Studio 中设置 SDK 路径，或在本机设置 `ANDROID_HOME`。也可以在项目根目录的 `local.properties` 中配置 `sdk.dir`，该文件应留在本地。

```sh
git clone https://github.com/BIANper/PowerExempt.git
cd PowerExempt
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
```

Windows 下用 `gradlew.bat` 替代 `./gradlew`。调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。

如需测试 R8 优化后的版本，可运行 `./gradlew :app:assembleRelease`，生成 `app/build/outputs/apk/release/app-release.apk`。

**签名提醒**　当前两个构建类型都使用本机调试签名，仅供本地测试。正式分发前需另行配置并妥善保管发布密钥。签名不同的 APK 无法直接覆盖安装。

## 项目结构

| 目录 | 用途 |
| --- | --- |
| [Kotlin 界面](app/src/main/kotlin/local/powerexempt) | `MainActivity` 管理读取会话，Compose 页面展示列表、详情和时间线 |
| [Java 数据层](app/src/main/java/local/powerexempt) | `Collector` 组织采集与解析，`Analysis` 负责统计，`History` 和 `ProcRecords` 处理按需读取的数据 |
| [AIDL 接口](app/src/main/aidl/local/powerexempt) | 应用与 Shizuku 服务之间的接口 |
| [资源](app/src/main/res) 和 [字体与许可](app/src/main/assets/fonts) | 图标、主题、字体及第三方许可 |

[数据来源与标签](docs/data-sources.md)列出查询命令和统计口径。[折叠屏过渡](docs/fold-transition.md)介绍两栏布局的绘制和合页传感器处理。摄像头位置动画仅适用于代码中已适配的机型。

## 已知限制

- 各应用的耗电量是 `batterystats` 的估算，整机放电量来自电量计，两者不一致是正常的。系统重新汇总统计的中途读到的估算不完整，应用会在首页提示，稍后刷新即可。
- 蓝牙耗电由系统按 UID 均摊，不能据此判断是谁在用蓝牙；移动网络耗电大致按收发的数据包数分摊，不按射频为谁工作了多久；共用 UID 的应用按进程 CPU 时间拆分耗电，是近似值。
- 进程的启动与结束来自系统事件日志，循环覆盖，只能回看最近一段；被绑定服务、被读取数据接口而启动时，系统不记录是谁发起的。
- 唤醒来源按原因名称里的关键字归类，名称因芯片平台而异，认不出的归入“其他”。
- 闹钟服务的统计从开机算起，耗电统计从上次充电算起，两边的闹钟次数对不上是正常的。
- 系统只保留最近一部分电池历史；统计很久没有清零时，时间线最早的一段可能已经不在。

## 许可

代码以 MIT 许可发布，见 [LICENSE](LICENSE)。随应用分发的第三方内容各按自己的许可：

| 内容 | 许可 |
| --- | --- |
| [Shizuku](https://github.com/RikkaApps/Shizuku) API | Apache-2.0 |
| Jetpack Compose、Material 3 | Apache-2.0 |
| [Nunito](https://github.com/googlefonts/nunito) 字体 | SIL OFL 1.1，许可文本见 [Nunito-OFL.txt](app/src/main/assets/fonts/Nunito-OFL.txt) |
| [Phosphor Icons](https://phosphoricons.com) | MIT，许可文本见 [Phosphor-LICENSE.txt](app/src/main/assets/fonts/Phosphor-LICENSE.txt) |
