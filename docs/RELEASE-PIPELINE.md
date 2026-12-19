# Flyme Music 发版流水线

脚本：`scripts/release-pipeline.py`（Python 3 标准库，无第三方依赖）。
默认 **dry-run**，真执行必须同时给 `--execute --yes`。脚本不含任何密钥：
GitHub 操作走本机 `gh` CLI 已登录账号，签名校验只比对证书指纹（公开信息）。

## 口径（与官网 worker / App 自更新一致）

- 官网 `site/_worker.js` 的 `/version.json` 优先读最新 Release 的资产
  `version.json`（字段 `version` / `versionCode` / `sha256` / `size` /
  `notes`，`version` 须与 tag 一致、`version` 须为 `x.y.z`），再组装出
  `apkUrl=<官网>/downloads/<apk 资产名>`、`downloads=[官网直链, GitHub 直链]`、
  `pageUrl`；清单缺失/不合规时回 503，官网与自更新暂停跟随。
- `/downloads/<文件>.apk|mp4|jpg` 由 worker 从最新 Release 资产流式转发
  （支持 Range）。宣传片资产名固定 `promo.mp4`、封面 `promo-poster.jpg`。
- App 查更新：官网清单与 GitHub Releases 并行竞速，任一先查到新版即用；
  版本新旧以 `versionCode` 优先。下载后验 SHA-256 + 包名/签名/版本/ABI，
  装前再验一次（fail-closed），PackageInstaller 会话安装、失败分类人话、
  可回落系统安装器。

## 发版前准备

1. 构建正式签名 APK，文件名惯例 `FlymeMusic-<version>-release.apk`
   （文件名会成为官网下载直链的一部分）。
2. 写更新说明 Markdown（Release body 与 `version.json` 的 `notes` 共用；
   `notes` 超过 4000 字会被 worker 截断，弹窗里看的就是它，写短一点）。
   支持标题/列表/粗体/链接/行内代码，App 内轻量渲染。
3. 本机装好 Android SDK build-tools（`aapt2`/`apksigner`）、JDK 17+、
   `gh` 并已 `gh auth login`。

## Dry-run（先跑这个）

```bash
python3 scripts/release-pipeline.py \
  --apk path/to/FlymeMusic-0.4.0-release.apk \
  --notes-file path/to/notes.md \
  --promo site/promo.mp4 --poster site/promo-poster.jpg
```

dry-run 做：`aapt2` 读包名/versionName/versionCode/ABI；`apksigner`
验签名方案（须 v2+）与证书 SHA-256 指纹（默认钉正式签名指纹，
换签名用 `--expected-cert-sha256` 显式指定）；算 APK SHA-256；
生成 `build/release-pipeline/<tag>/version.json` 并打印；
打印完整发版计划。**不上传任何东西。**

可选交叉校验：`--expected-version 0.4.0 --expected-version-code 17`，
与 APK 内不一致直接失败。

## 真执行

```bash
python3 scripts/release-pipeline.py \
  --apk path/to/FlymeMusic-0.4.0-release.apk \
  --notes-file path/to/notes.md \
  --promo site/promo.mp4 --poster site/promo-poster.jpg \
  --execute --yes
```

顺序（切换点在第 6 步，之前用户无感知）：

1. 记录当前 Latest 与官网清单快照（写 `rollback-info.json`，回滚目标）。
2. 建**草稿** Release（已有草稿复用；同 tag 已公开则中止，不覆盖已发版）。
3. **先上传附件**：APK、`promo.mp4`、`promo-poster.jpg`。
4. 核对 GitHub 资产 `digest`/`size` 与本地 SHA/大小一致。
5. **最后上传 `version.json`**。
6. 发布草稿并标 Latest —— 官网 worker 随即跟随新版。
7. 轮询回核官网 `/version.json` 切到新版且 SHA 一致
   （worker 对 GitHub 有约 5 分钟缓存，默认等 420 秒，`--verify-timeout` 可调）。
8. 下载直链 `<官网>/downloads/<apk>` 整包流式回核 SHA-256
   （`--skip-download-verify` 可跳过，不推荐）。
9. 第 7/8 步失败自动回滚（`--no-auto-rollback` 可关，不推荐）。

发版后提醒：`site/version.json` 静态兜底仍是旧版。worker 正常时不影响；
有空把生成的 `version.json` 同步进 `site/` 并提交推送，worker 挂时兜底
才跟得上。脚本不会直接覆盖 `site/version.json`。

## 回滚

自动回滚与手动回滚同一逻辑：**上一版重新标 Latest → 新版转草稿 →
回核官网清单恢复**。注意不要把旧 `version.json` 传到新版 Release 上：
worker 会因 `version` 与 tag 不一致回 503，官网与自更新会一起停。

手动回滚（例如发版后才发现问题）：

```bash
python3 scripts/release-pipeline.py --rollback \
  --tag v0.4.0 --previous-tag v0.2.6 --execute --yes
```

或纯 gh 两条命令（效果相同，少了官网回核）：

```bash
gh release edit v0.2.6 -R XTH-LOVE/FlymeMusic-Android --latest
gh release edit v0.4.0 -R XTH-LOVE/FlymeMusic-Android --draft=true
```

发布前失败（草稿阶段）不用回滚：官网与用户不受影响，草稿留着续跑
脚本即可，或手动删掉草稿 Release。

## 常见失败

| 现象 | 原因 / 处理 |
|---|---|
| 证书指纹不一致 | 拿了 debug 包或换了签名；确认是正式签名包，确属换签名用 `--expected-cert-sha256` |
| versionName 不是 x.y.z | worker 只认 `x.y.z`，带 `-beta` 等后缀官网会 503；改版本号 |
| tag 与 versionName 不一致 | 清单与 tag 对不上 worker 回 503；tag 用 `v<versionName>` |
| 同 tag 已公开 / 已是 Latest | 脚本不覆盖已发版；升版本号，或手动撤下后重跑 |
| 官网清单迟迟不切换 | worker 缓存约 5 分钟；超过 `--verify-timeout` 会自动回滚，先查 GitHub Release 资产是否齐 |
| 找不到 aapt2/apksigner/java | 装 build-tools/JDK，或 `--build-tools <目录>`、设 `JAVA_HOME` |
