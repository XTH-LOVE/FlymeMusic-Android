# Flyme Music for Android

一款真原生 Android 音乐播放器，Kotlin + Jetpack Compose + Media3 开发，界面采用 Apple 式设计语言：空气底、墨色排版、大圆角卡片，玻璃只浮在控件层。

由 [XTH-LOVE](https://github.com/XTH-LOVE) 独立开发维护。

## 功能

- **多音源**：网易云 / QQ / Joox / 本地音乐，内嵌本地服务多平台解析 + 备用通道自动回落；每个音源可独立开关，带音源健康自检
- **封面取色**：播放页按每首歌的封面实时生成多色调色盘，光晕与界面配色随歌流动
- **逐字歌词**：逐字高亮、翻译与罗马音可拆分显示，锁屏歌词、桌面小组件
- **发现**：每日推荐、私人 FM、推荐歌单、评论、MV、歌手关注
- **AI 音乐管家**：填入自己的 API Key 即可使用，自动拉取上游模型，支持长期记忆与连续语音对话
- **离线与备份**：歌曲下载离线听，歌单导入导出与数据备份
- **原生细节**：后台播放、通知栏与锁屏控制、四种循环模式、迷你播放栏、软件自更新、崩溃日志一键分享

## 技术栈

| 项目 | 说明 |
| --- | --- |
| 语言 / UI | Kotlin、Jetpack Compose |
| 播放引擎 | Media3（ExoPlayer） |
| 最低系统 | Android 8.0（API 26） |
| 目标系统 | Android 15（API 35） |
| 架构 | arm64-v8a |
| 包名 | `com.xthlove.flymemusic` |

## 构建

需要 JDK 17 与 Android SDK（compileSdk 35）。

```bash
git clone https://github.com/XTH-LOVE/FlymeMusic-Android.git
cd FlymeMusic-Android
./gradlew assembleDebug
```

构建 Release 版需要自备签名：在项目根目录放置自己的 `release.keystore` 与 `keystore.properties`（格式见 `app/build.gradle.kts` 中的签名配置）。签名文件不随仓库分发，请勿提交到 Git。

## 下载

正式版 APK 在本仓库的 [Releases](https://github.com/XTH-LOVE/FlymeMusic-Android/releases) 页面发布，App 内也可检查更新。

## 说明

- 本项目为个人学习与自用作品，与魅族 Flyme、Apple 及各音乐平台无任何关联。
- 音乐版权归各平台及权利方所有，本 App 仅作播放工具，不提供、不存储任何音乐文件。
- 部分功能有额外条件：超级岛需小米白名单，听歌识曲需自备 AudD token，AI 管家需自备 API Key。
- 内嵌的本地音源服务基于 go-music-api，遵循其原有许可证（AGPL）。

## 许可证

本仓库代码暂未声明开源许可证，保留全部权利。学习交流欢迎，二次分发请先联系作者。
