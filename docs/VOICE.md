# 离线语音（SenseVoice / 流式 Zipformer / Silero VAD）

## 现状（如实）

- 代码已接：模型按需下载（断点续传 + SHA-256 校验 + 解包）、
  流式 partial、VAD 断句、语音点歌/AI 语音/搜索语音/车载控制、
  TTS 逐句朗读与打断、下载引导与模型管理页、试说与说歌名挑战。
- **识别引擎 sherpa-onnx 1.12.34 官方 AAR 已打包**
  （github.com/k2-fsa/sherpa-onnx Releases
  `sherpa-onnx-1.12.34.aar`，47,194,272 字节，
  SHA-256 9042637b206ef2dd98ea3a2fe28ffaa7e8767557848d94b5e25c268db188535b，
  Apache-2.0；含四 ABI，abiFilters 只打 arm64-v8a 进 APK）。
  桥接 `voice/SherpaBridge.kt` 反射面已按该版 classes.jar
  javap 核实并修正三处：Vad 两参构造、
  VadModelConfig.sileroVadModelConfig、
  OnlineRecognizer.createStream(hotwords)。
  模型下载完成即识别可用，语音点歌/试说走真识别；
  真机效果待装包验证。

## 模型与下载源

默认地址为 sherpa-onnx 官方发布（asr-models），
2026-12-19 查官方文档核实 SenseVoice int8 与 silero_vad.onnx
的地址；流式 Zipformer 中文 14M 按官方模型清单文件名同源拼接。
大小为公开资料约数（SenseVoice int8 约 160MB、
Zipformer 14M 约 70MB、Silero VAD 约 2MB），
界面标注「约」，真实大小以服务器 Content-Length 与落盘实测为准。

SHA-256：官方发布未提供可核实的校验值，**内置不写死、绝不编造**。
模型管理页每个包可填入核实过的期望 SHA 强制校验
（不符删包判失败可重试）；未填时下载后计算实际值展示供核对。
下载地址同样可改（镜像），公网明文 http 会被拒绝。

解包：官方模型是 .tar.bz2，Android 标准库无 bzip2，
`voice/BZip2Tar.kt` 为纯 Kotlin 解码（Huffman+BWT+两级 RLE，
块/组合 CRC 校验，算法已用等价实现对多组数据验证，
Kotlin 转写本身未经编译验证）。

## 行为口径

- 引导：首启同意后自动弹一次（讲清离线/快/隐私好处），
  跳过后不再自动弹；语音入口未就绪时再提示，
  可选「不再提醒」（设置可恢复）。
- 录音：首次确认门禁（SystemGates.RECORD_AUDIO）→ 系统权限，
  拒绝不反复骚扰，降级打字/系统识别。
- 识别：流式 Zipformer 边说边出字（partial）；
  SenseVoice 整句识别 + Silero VAD 断句，
  VAD 模型没下时能量端点兜底（如实降级，不冒充 Silero）。
- 朗读：系统 TTS 兜底，逐句切分排队；
  新句/点麦克风/发新消息立刻打断旧朗读。
