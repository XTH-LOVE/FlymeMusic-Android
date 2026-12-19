# 自定义音源（LX Music 脚本兼容）

设置 → 音源 → 自定义音源（LX 脚本）。用户导入 `.js` 音源脚本（文件 / 粘贴 /
URL 下载后确认），App 在沙箱中执行。**不内置任何第三方脚本**，仅随包一份
自写协议示例（`assets/lx/sample-source.js`，模拟数据，导入后默认不启用）。

## 协议兼容面

对齐 LX Music 自定义音源公开格式：

```js
const { EVENT_NAMES, request, on, send, utils, env, version, currentScriptInfo } = globalThis.lx

on(EVENT_NAMES.request, ({ action, source, info }) => { /* 返回 Promise */ })
send(EVENT_NAMES.inited, {
  sources: {
    wy: { name: '网易云', type: 'music',
          actions: ['musicUrl', 'lyric', 'pic'],
          qualitys: ['128k', '320k', 'flac'] },
  },
})
```

| 能力 | 状态 | 说明 |
| --- | --- | --- |
| 脚本头元数据 | ✅ | `@name/@description/@version/@author/@homepage`，导入确认与列表展示 |
| `send(inited, {sources})` | ✅ | 平台键任意；标准键 wy=网易 / tx=QQ / kg=酷狗 / kw=酷我 / mg=咪咕 |
| `on(request)` musicUrl | ✅ | `info={type, musicInfo}`，返回直链字符串（或 `{url}`）；type 按用户音质与脚本 qualitys 向下取档（999→flac24bit/flac） |
| `on(request)` lyric | ✅ | 返回 `{lyric,tlyric,rlyric,lxlyric}` 或 LRC 字符串；lxlyric 去逐字标签按普通 LRC 解析（逐字轴不还原） |
| `on(request)` pic | ✅ | 返回封面 URL 字符串 |
| `on(request)` search | ✅ 扩展 | LX 标准无此动作；脚本声明 `search` 才调用，`info={keyword,page,limit}`，返回歌曲对象数组。未声明时宿主按子源平台走平台曲库搜索（wy→网易/tx→QQ/kg→酷狗/kw→酷我/mg→咪咕，与 LX Music 本体一致），结果打标 `lx:<脚本id>:<键>`、播放路由回脚本取链 |
| `lx.request(url, options, cb)` | ✅ | method/headers/body/form/formData（字符串字段）/timeout；回调 `(err, resp)`，resp=`{statusCode,statusMessage,headers,body}`，JSON 响应 body 已解析；返回取消函数 |
| `send(updateAlert, {log, updateUrl})` | ✅ | 记录在脚本详情，不弹窗、不自动更新 |
| `utils.crypto.md5/aesEncrypt/rsaEncrypt/randomBytes` | ✅ | AES 支持 aes-128/192/256 的 ecb/cbc（PKCS5 填充）；RSA 为 PKCS#1 v1.5，公钥须 X.509 PEM/base64 |
| `utils.buffer.from/bufToString` | ✅ | utf8/hex/base64/binary；返回 Uint8Array（非 Node Buffer 全集） |
| `utils.zlib.inflate/deflate` | ✅ | 返回 Promise<Uint8Array>；inflate 兼容裸 deflate |
| `env` / `version` / `currentScriptInfo` | ✅ | env=`mobile`，含 rawScript |
| 顶层 await / 现代语法 | ✅ | 脚本在 async IIFE 中执行，V8 引擎 |

### 不兼容 / 边界

- 无 Node 环境：`require`、`process`、`Buffer` 全局、文件系统均不存在；
  依赖 Node 内置模块的脚本跑不了。
- 联网只能 `lx.request`：fetch/XHR/WebSocket/Worker 被封；formData 文件字段不支持；
  响应体上限 4MB（超限截断不抛错，Range 探测直链的脚本靠状态码/头判断），utils 单次数据上限 1MB，脚本体积上限 2MB。
- 返回值必须可 JSON 序列化（字符串/普通对象/数组）。
- 搜索页筛选含 LX 子源平台（`LX·QQ音乐` 等，横滑胶囊追加在
  全部/网易云/QQ/Joox 之后）；不并入「全部」合并搜索（与平台
  结果重复、去重会挤掉 LX 条目）。音源管理页脚本卡下逐子源
  平台开关（disabledKeys 落盘），关掉的平台不进搜索筛选、
  播放也不走该脚本。导入/启用后自动初始化声明子源。
- 脚本返回的直链若不可播，播放器报错后不会自动回落现有通道重试同一首
  （回落发生在取链失败阶段）；连续失败会进冷却，之后自动走现有通道。

## 沙箱实现

工程与本地 Maven 缓存均无 QuickJS/Rhino 依赖，离线无法引入，故用系统
WebView（Chromium V8）隔离执行，零 APK 体积增量，语法兼容面优于
Rhino 子集。每脚本一个独立隐藏 WebView（about:blank）：

- 关闭文件/内容访问、DOM 存储、数据库、混合内容与缓存；
- `shouldInterceptRequest` 拦截一切页面网络，禁止导航；
- 桥对象只暴露 `postMessage` / `callSync` 两个方法，
  脚本触不到文件、账号、密钥与本地数据；
- 前置脚本（`assets/lx/prelude.js`）再封 fetch/XHR/WebSocket/Worker/
  localStorage/sessionStorage/indexedDB；
- `lx.request` 由宿主执行：仅 http/https，拒绝回环/内网/链路本地/
  `.local/.lan` 地址（重定向逐跳校验），超时钳制 1–30s，
  每脚本并发 8、每分钟 600 次（聚合脚本单曲试 10–20 个后端，旧 60 次/分钟播几首即耗尽），实际访问域名记录在详情；
- 动作超时（取链 20s / 其他 25s / 初始化 15s）即销毁该 WebView
  （同步死循环无法软中断），下次使用重建；禁用/删除立即销毁；
- 会话懒创建：冷启动不执行任何用户脚本。

代价：WebView 须主线程创建；每个已启用且用过的脚本常驻一个 WebView
实例（数 MB 级内存）。脚本很多时建议只启用常用的。

## 回落与健康排序

- musicUrl：启用脚本按健康分（成功率 EWMA 主导 + 延迟 + 手动顺序）
  先试，连续失败 5 次冷却 2 分钟跳过；全部失败回落现有通道
  （本地 Go / Meting / GD / 跨源匹配），LX 子源曲目先还原平台
  形态再走平台通道，原链路不受影响。
- lyric / pic：脚本先试（未声明该动作直接跳过、不记失败），
  拿不到再走现有通道。
- 未初始化过的脚本首次参与时先跑 inited 握手，未声明对应平台/动作
  直接跳过且不记失败。

## 存储

`filesDir/lx-sources/`：`index.json`（记录/开关/顺序/健康，原子写）+
`<id>.js`（正文）。不进账号云同步、不进备份导出。同内容（sha256）
重复导入视为更新，保留开关/顺序/健康。

## 验证

- 单元测试：`app/src/test/.../LxProtocolTest.kt`（协议解析/加密/域名校验）。
- 协议 mock：`node docs/lx-protocol-mock.mjs` 用真实 prelude + 示例脚本
  走通 inited/musicUrl/lyric/pic/search 与沙箱旁路封堵。
- 真机验证待构建后进行（WebView 行为、真实第三方脚本兼容性）。
