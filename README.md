<div align="center">

<img src="site/icon-512.png" width="120" alt="Flyme Music 图标">

# Flyme Music for Android

### 音乐，本该如此流动。

一款真原生 Android 音乐播放器 —— 不是套壳，不是网页打包。<br>
Kotlin + Jetpack Compose + Media3 从零构建，界面采用 Apple 式设计语言：<br>
空气底、墨色排版、大圆角、玻璃只浮在控件层。

[![Android](https://img.shields.io/badge/Android-8.0%2B-1A9E6F?style=flat-square&logo=android&logoColor=white)](https://github.com/XTH-LOVE/FlymeMusic-Android/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-111114?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Media3](https://img.shields.io/badge/Media3-ExoPlayer-111114?style=flat-square)](https://developer.android.com/media/media3)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-63636A?style=flat-square)
[![Developer](https://img.shields.io/badge/Developer-XTH--LOVE-1A9E6F?style=flat-square&logo=github&logoColor=white)](https://github.com/XTH-LOVE)

[下载正式版](https://github.com/XTH-LOVE/FlymeMusic-Android/releases) · [功能一览](#-功能一览) · [音源架构](#-音源架构) · [自己构建](#-自己构建) · [常见问题](#-常见问题)

</div>

---

## ✨ 为什么做它

市面上的音乐 App 要么广告满屏，要么臃肿卡顿，要么界面停留在上个时代。Flyme Music 的出发点很简单：

> **把播放器做回播放器** —— 打开就能听，界面干净得像一张唱片，功能却一个不少。

它由 [XTH-LOVE](https://github.com/XTH-LOVE) 独立开发维护，从网页版一路演进到今天的真原生 Android 版：后台播放、通知栏控制、锁屏歌词、桌面小组件，全部是原生体验；切歌、滑动、取色动画，全部跑在 Compose 的帧率上。

## 🎨 设计语言

整套界面遵循一套克制的设计系统，而不是随手堆控件：

| 元素 | 规范 |
| --- | --- |
| 底色 | 空气底 `#F3F4F6`，带极淡的冰蓝 / 暖银 / 薄荷光晕，永远不是死白 |
| 主色 | 墨色 `#111114`，翡翠绿 `#1A9E6F` 只作克制点缀 |
| 卡片 | 近实色白、26dp 同心圆角、发丝描边、极柔阴影 |
| 玻璃 | 只用于悬浮控件层：迷你播放栏、底部标签栏、圆钮 —— 内容卡永不做玻璃 |
| 字体 | 系统字体，粗细对比拉开层级，大数字用等宽数字 |
| 图标 | 磨砂玻璃唱片 + 墨色盘标 + 一道翡翠声波弧 |

**封面取色**是播放页的灵魂：每首歌都会从封面提取主色、辅色、点缀色三色调色盘，光晕、背景、控件色随歌曲平滑流动过渡 —— 不是固定一种颜色，也不是生硬换色，而是整页跟着这首歌「呼吸」。

## 🚀 功能一览

### 🎧 播放核心

- Media3 / ExoPlayer 原生播放引擎，后台播放、通知栏、锁屏、耳机线控全支持
- 四种循环模式（顺序 / 随机 / 单曲 / 列表），播放队列可视化管理
- 迷你播放栏常驻：方形封面探出条身、歌名 - 歌手、红心、播放、队列，一眼一手
- 播放页左滑进歌词、歌词页右滑返回，手势跟手
- AutoMix 智能串烧、副歌循环、静音跳过、黑胶音效、环境音混音、双耳分轨等进阶玩法
- 均衡器与音效调节，耳机双击 / 三击动作可自定义

### 🌐 多音源，一套逻辑

- **网易云 / QQ / Joox / 本地音乐** 四大音源统一搜索、统一播放、统一歌单
- 每个音源独立开关，关掉就不参与搜索与播放；平台音源与解析通道双组开关
- 解析通道多路并行：内嵌本地服务多平台解析、GD 聚合接口、Meting 备用，**哪个好用哪个先上，失败自动回落下一条**，不绑死任何一家
- 音源健康自检：一键测每个通道的可用性与延迟，结果一目了然
- 音频直连平台 CDN 播放，解析只负责拿链接，速度不打折

### 📝 歌词，一字一句

- **逐字歌词**逐字点亮，跟着唱到哪亮到哪
- 翻译、罗马音可拆分显示，默认只显原文，想看再开
- 锁屏歌词、桌面歌词悬浮窗、通知栏歌词，三处同步
- 歌词弹幕、歌词壁纸、歌词手账、歌词心电图等一整套歌词玩法

### 🔍 发现与曲库

- 每日推荐、私人 FM、今日电台、推荐歌单，每次打开都是新的
- 歌单广场、歌手主页、评论、MV（全屏横屏、捏合放大）、歌手关注与动态提醒
- 本地音乐扫描、收藏、最近播放、听歌统计与年度听歌人格
- 歌单导入导出与数据备份，换机不丢歌单；备份分享 + 定期提醒

### 🤖 AI 音乐管家

- 填入你自己的 API Key 即可启用，自动拉取上游模型列表，不用手动填模型名
- 一句话点歌、按场景生成歌单、AI 陪听电台
- 长期记忆：记得你的口味，越聊越懂你
- 连续语音对话，输入栏键盘避让做满，不被迷你播放器遮挡
- 推荐与歌单全部走真实音源数据，绝不编造不存在的歌

### 👥 一起听

- **6 位短口令建房**，朋友输口令或点链接即可加入，同队列、同进度
- Supabase Realtime 实时同步：房主暂停 / 继续 / 切歌，成员端自动跟随，不用反复发链接
- 房间页有实时成员列表、聊天与表情、点歌队列，房主统一控制播放
- 静默共听模式：只看同步状态，不聊天、不弹提示，安安静静一起听

### ☁️ 账号与云同步（0.4.0，可选）

- **邮箱验证码登录**，不用设密码；不登录本地功能全部可用，数据不上云
- 登录后收藏、歌单、听歌统计、设置与主题跨设备同步，昵称头像一起带走；两边都改过时收藏歌单合并、设置主题后写胜、统计合并只增不减
- 自建云端项目时，先在 Supabase SQL Editor 运行 [`supabase/040_account_sync.sql`](supabase/040_account_sync.sql) 建表（RLS 仅本人读写），并在 Auth 邮件模板（Magic Link / Confirm signup）正文加上验证码占位符 `{{ .Token }}`；项目地址与公开密钥在 App 设置里可改，留空恢复默认

### 📥 离线与系统融合

- 歌曲下载离线听，存公共目录 `Music/FlymeMusic`，文件管理器里看得见、找得到
- 三款桌面小组件，锁屏与超级岛适配（超级岛需小米白名单）
- 软件自更新：查 GitHub Releases、App 内下载（断点续传 + 镜像兜底）、装前验包名与签名防假包
- 流量统计与省流模式，听歌用了多少流量心里有数
- 崩溃日志一键分享，出了问题把日志发给开发者就能定位

### 🎲 创意玩法（持续增加中）

封面墙、猜歌游戏、睡眠电台、跑步配速、天气电台、心情日记、照片配乐、哼唱找歌、听歌识曲（需自备 AudD token）、时光机、足迹地图……这些不是噱头列表，是已经写进 App 的真实页面。

### 🛡️ 正规产品该有的，一样不少

首次同意书、隐私政策、用户协议、开源许可、权限与数据清单、注意事项、致谢 —— 全部按 App 的真实行为逐项写明，权限逐项说明用途，本地数据可查可清。没有乱七八糟的引导弹窗，同意一次，之后只剩音乐。

## 🏗️ 音源架构

```mermaid
flowchart LR
    A[搜索 / 播放请求] --> B{音源路由}
    B --> C[网易云]
    B --> D[QQ 音乐]
    B --> E[Joox]
    B --> F[本地音乐]
    C & D & E --> G{解析通道<br/>按可用性排序}
    G --> H[内嵌本地服务]
    G --> I[GD 聚合接口]
    G --> J[Meting 备用]
    H & I & J -->|失败自动回落| K[平台 CDN 直链]
    K --> L[Media3 播放]
```

设计原则：**单点故障不存在**。任何一条通道被拦、超时、限流，路由层自动切下一条，用户只感受到「歌放出来了」。

## 🧱 工程结构

```text
app/src/main/java/com/xthlove/flymemusic/
├── ai/        AI 音乐管家：引擎、记忆、语音、电台、年度人格
├── data/      音源层：多平台 API、路由回落、健康自检、下载、备份、统计
├── player/    播放层：Media3 服务、AutoMix、音效、频谱、环境音
├── ui/        界面层：发现 / 曲库 / 统计 / 我的、播放页、歌词、创意玩法
└── widget/    桌面小组件、锁屏歌词、悬浮歌词
app/libs/
└── gomusic.aar   内嵌本地音源服务（Go 编译）
```

## 📱 系统要求

| 项目 | 要求 |
| --- | --- |
| 系统 | Android 8.0（API 26）及以上 |
| 架构 | arm64-v8a（近年的手机基本都是） |
| 安装包 | 约 11.4 MiB（以最新 Release 实际大小为准），正式签名 |
| 网络 | 在线音源需要网络；本地音乐与已下载歌曲可离线听 |

## ⬇️ 下载安装

正式版 APK 在本仓库的 **[Releases](https://github.com/XTH-LOVE/FlymeMusic-Android/releases)** 页面发布。

1. 下载最新版 APK 直接安装即可
2. 从旧测试版升级：先在旧版里备份导出，再卸载旧版装正式版（签名不同）；此后正式版同签名覆盖安装，不清数据
3. 装好后 App 内可自动检查更新，新版本不用再手动找包

## 🔨 自己构建

需要 **JDK 17** 与 **Android SDK（compileSdk 35）**，Gradle 8.9 由 Wrapper 自动下载。

```bash
git clone https://github.com/XTH-LOVE/FlymeMusic-Android.git
cd FlymeMusic-Android
./gradlew assembleDebug
```

构建 Release 版需要自备签名：在项目根目录放置自己的 `release.keystore`，并新建 `keystore.properties`：

```properties
storeFile=release.keystore
storePassword=你的密码
keyAlias=你的别名
keyPassword=你的密码
```

> ⚠️ 签名文件与密码**绝不进 Git**。本仓库的 `.gitignore` 已默认排除 `*.keystore`、`keystore.properties` 与 `local.properties`，请勿手动添加。

## 📝 更新日志

### v0.4.2（2026-12-26）

- 一起听信令迁自建后端：优先连自建 WebSocket 信令，连不上自动回落 Supabase 备用信令，状态如实显示；账号、社区仍走 Supabase
- 一起听顺流程：播放页一键建房（当前歌+队列、昵称自动取账号名）、二维码与链接邀请、双头像同步状态、口令小胶囊
- 一起听稳同步：时钟偏移校准、进度漂移自动纠正、断线重连补齐、房主退出自动转移不散房
- 一起听好玩：队列标注谁点的歌、全员可加歌（房主可关）、表情喷洒、长按语音条（语音消息，非实时连麦）、房主踢人与权限开关、结束听歌小票
- 发现页改版：时段场景入口、大封面主推卡、横滑扇形歌单、榜单大序号；多处新动效（推荐交错入场、电台波形描边、数字滚动、海报拖拽回弹、液态开关、唱片点按加速）
- 注意：一起听双方都要更新到 0.4.2，新旧版本走不同信令互相看不见

### v0.4.1（2026-12-20）

- 接入自有后端通道：网易 / QQ 搜索、歌词与封面备用，设置页可开关，健康自检包含自有后端
- LX 音源修复：取链超时放宽、同歌只记一次失败不再连环冷却、逐平台字段对齐、报错带每个脚本的原因
- 本地服务音源修复：咪咕 / 酷我 / 酷狗等先拉起本地 Go 服务再判启用，修掉「本地服务启动中」死循环
- 搜索按钮跟随音源开关；跨源兜底扩到酷我 / 酷狗 / 咪咕 / QQ，搜到的歌播不了自动换源找完整版

### v0.4.0（2026-12-20）

- 账号云同步、歌单社区、一起听大厅、LX 音源插件、离线语音点歌、新图标开屏与 22 个动效，试听片段不再冒充整曲

## 🚀 发版约定（维护者）

每个 Release 必须随 APK 一起上传结构化清单资产 `version.json`，
官网 worker 与 App 自更新只认它（不从发布说明正文猜版本号）：

```json
{
  "version": "0.4.2",
  "versionCode": 19,
  "sha256": "<APK 的 SHA-256 小写十六进制>",
  "size": 26022047,
  "notes": "更新说明…"
}
```

`version` 须与 tag 一致，`versionCode` 须与 APK 内一致。
缺清单时官网 `/version.json` 返回 503、App 官方通道报清单
不完整（GitHub 通道不受影响）。同时按
[`docs/AGPL_CORRESPONDING_SOURCE.md`](docs/AGPL_CORRESPONDING_SOURCE.md)
附对应源代码包。

## ❓ 常见问题

<details>
<summary><b>为什么搜不到 / 放不了某首歌？</b></summary>

先到设置里跑一次「音源健康自检」，看哪条通道不通；也可以换一个音源搜同一首歌。解析通道会自动回落，多数情况下等几秒重试即可。个别歌曲因平台版权在所有音源都下架时，确实放不了。
</details>

<details>
<summary><b>后台播放被杀怎么办？</b></summary>

在系统设置里把 Flyme Music 加入电池白名单 / 允许自启动。不同厂商路径不同，一般在「设置 → 应用 → Flyme Music → 电池」里选「无限制」。
</details>

<details>
<summary><b>AI 管家怎么开？</b></summary>

在 AI 页面填入你自己的 API Key，App 会自动拉取该服务商的模型列表，选一个就能聊。Key 只存在你手机本地，不上传到开发者服务器（开发者也没有服务器）。
</details>

<details>
<summary><b>下载的歌存在哪？</b></summary>

公共目录 `Music/FlymeMusic`，用文件管理器就能看到，也可以拷到电脑上。
</details>

<details>
<summary><b>为什么只有 arm64 版？</b></summary>

内嵌的本地音源服务是 arm64 编译的，且近年的 Android 手机几乎都是 arm64。老旧 32 位设备暂不支持。
</details>

## 🗺️ 规划中

- [ ] 更多创意玩法与场景电台
- [ ] 歌单跨平台迁移增强
- [ ] 桌面小组件样式扩充
- [ ] 持续跟进音源通道可用性

## 🤝 参与

- 遇到 Bug：带上 App 内的崩溃日志或复现步骤，到 [Issues](https://github.com/XTH-LOVE/FlymeMusic-Android/issues) 反馈
- 有想法：同样欢迎开 Issue 聊，好的点子会被认真考虑
- 点个 Star ⭐ 是对独立开发者最直接的鼓励

## 📜 说明与免责

- 本项目为个人学习与自用作品，与魅族 Flyme、Apple 及各音乐平台**无任何关联**，界面设计仅受其设计语言启发。
- 音乐版权归各平台及权利方所有。本 App 仅作播放工具，不提供、不存储、不分发任何音乐文件；请支持正版。
- 部分功能有额外条件：超级岛需小米白名单，听歌识曲需自备 AudD token，AI 管家需自备 API Key。
- 内嵌的本地音源服务基于 [go-music-api](https://github.com/guohuiyuan/go-music-api)（作者 guohuiyuan，含底层库 music-lib）构建，以 AGPL-3.0 授权；出处、对应源代码获取方式与当前补齐状态见 [`docs/AGPL_CORRESPONDING_SOURCE.md`](docs/AGPL_CORRESPONDING_SOURCE.md)，许可证全文见 [`docs/licenses/AGPL-3.0.txt`](docs/licenses/AGPL-3.0.txt)。其余第三方组件的许可见 App 内「开源许可」页。

## 📄 许可证

除下述第三方组件外，本仓库自有代码暂未声明开源许可证，保留全部权利；欢迎查看与学习交流，二次分发或商用请先联系作者 [XTH-LOVE](https://github.com/XTH-LOVE)。

第三方组件不受上述保留全部权利声明影响，各按其自身许可证授权：内嵌的 go-music-api / music-lib 以 **AGPL-3.0** 授权（全文见 [`docs/licenses/AGPL-3.0.txt`](docs/licenses/AGPL-3.0.txt)，对应源代码获取方式与发布阻断清单见 [`docs/AGPL_CORRESPONDING_SOURCE.md`](docs/AGPL_CORRESPONDING_SOURCE.md)），其余组件（Jetpack Compose、Media3、Kotlin、Coil 等）以 Apache-2.0 / BSD-3-Clause 等许可证授权，清单见 App 内「开源许可」页。

---

<div align="center">

**Flyme Music** · 由 XTH-LOVE 用 ❤️ 和很多个深夜做成

*音乐，本该如此流动。*

</div>
