# Baseline Profile

现状（0.3.0）：已配骨架，未真机生成。

- `app/src/main/baselineProfiles/baseline-prof.txt`：手写启动关键路径规则
  （MainActivity 入口 + 四页/播放页/主题等类加载）。AGP 8.7 会自动把
  `src/main/baselineProfiles/` 合并进 APK 的 baseline profile，
  无需 baselineprofile 插件即可生效。
- `app/build.gradle.kts` 显式依赖 `androidx.profileinstaller:profileinstaller`
  （此前已由 Compose 传递引入，显式声明防传递依赖变化后丢失），
  负责在不支持云 profile 的设备上本地安装 profile。

## 真机生成（覆盖手写骨架）

需要一台已 root 或 Android 13+ 的真机/模拟器（生成要在设备上跑
Macrobenchmark 的 BaselineProfileRule，本机 VM 无设备，未执行）：

1. 新建 `:baselineprofile` 模块（com.android.test + androidx.baselineprofile
   插件，targetProjectPath = ":app"），在根 build.gradle.kts 与
   settings.gradle.kts 注册（生成完可保留模块，日常构建不参与）。
2. 写 BaselineProfileGenerator：启动 App → 等发现页出现 → 切曲库/统计/我的
   → 点一首歌进播放页 → 返回，覆盖冷启动 + 四页 + 播放页关键路径。
3. 跑 `./gradlew :app:generateReleaseBaselineProfile`，
   生成的 baseline-prof.txt 会写回 `app/src/main/baselineProfiles/`，
   覆盖手写骨架后提交。
4. 验证：`./gradlew :app:assembleRelease` 后用
   `unzip -l app-release.apk | grep baseline` 确认 dexopt/baseline.prof 存在，
   并在真机上对比冷启动耗时（Macrobenchmark StartupTimingMetric）。

注意：手写规则只含类加载与已核实签名的方法，不含 Compose 内部方法；
真机生成后以生成文件为准，手写骨架不要再手工维护。
