# AGPL 对应源代码说明（go-music-api / music-lib）

## 组件与许可证

- 组件：内嵌本地音乐服务，由 Go 项目
  [go-music-api](https://github.com/guohuiyuan/go-music-api)
  （作者 guohuiyuan，含底层库 music-lib）经 gomobile bind 编译为
  Android AAR（`app/libs/gomusic.aar`，arm64-v8a），App 内以
  回环地址本地服务形式运行。
- 许可证：GNU Affero General Public License v3.0（AGPL-3.0），
  全文见 [`licenses/AGPL-3.0.txt`](licenses/AGPL-3.0.txt)。
- 该组件按「现状」提供，不附带任何担保（AGPL-3.0 第 15、16 条）。

## 对应源代码（Corresponding Source）应包含什么

依据 AGPL-3.0 第 6 条，分发含该组件的 APK 时，必须同时提供
该组件的对应源代码，至少包括：

1. 实际使用的 go-music-api / music-lib **精确版本**（上游提交
   哈希或 tag），不是「最新版」链接；
2. 本应用所加的移动端封装源码（`mobile/` 目录，含
   `Mobile.start/stop/port/isRunning` 的 Go 实现）；
3. 对上游的全部修改（以补丁或完整源码树形式）；
4. 重新构建 AAR 所需的脚本与说明：Go 版本、gomobile 版本、
   构建命令、目标 ABI；
5. 许可证全文与上游版权声明。

## 当前状态（发布阻断项）

截至本文档写入时，本仓库**尚未**包含上述第 1、2、4 项：
仓库里只有编译好的 `gomusic.aar` 与生成的 Java 绑定，
没有 `mobile/` 封装源码，也没有记录所用上游的精确提交。
因此在补齐之前，**不得声称对应源代码已随仓库提供**，
含该组件的新版本发布应先完成下面的补齐清单：

- [ ] 确认 AAR 实际使用的 go-music-api / music-lib 提交哈希，
      记录在本文件；
- [ ] 把 `mobile/` 封装源码与构建脚本放入仓库
      （建议 `third_party/go-music-api/`）；
- [ ] 每个 Release 附一份对应源代码包资产
      （如 `corresponding-source-<version>.tar.gz`），
      或保证仓库对应 tag 能完整重建该 AAR；
- [ ] 在 Release 说明中链接该源码包。

## 获取渠道

补齐后，对应源代码可通过以下任一渠道获取（至少保证一条真实
可用）：

1. GitHub 仓库 <https://github.com/XTH-LOVE/FlymeMusic-Android>
   的对应 tag / Release 资产；
2. 发邮件至 2678049088@qq.com 索取，主题注明
   「AGPL 对应源代码」与所用 App 版本。

在补齐清单完成前，邮件索取是唯一承诺渠道，维护者须能实际
提供上述源码；若无法提供，应暂停分发含该组件的版本。

## 与本仓库自有代码许可的关系

本仓库自有代码暂未声明开源许可证（保留全部权利），第三方
组件各按自身许可证授权。AGPL 组件与自有代码的组合分发
义务范围（是否构成同一作品、对应源代码范围）涉及具体法律
判断，维护者应在正式对外分发前自行核实；本文档只如实记录
组件来源、许可证与源码提供状态，不构成法律意见。

## 本地服务鉴权残留

AAR 绑定接口没有鉴权参数，本地服务只绑 127.0.0.1 随机端口，
同机其他 App 在运行期间理论上可探测调用。App 侧已改为按需
启动 + 闲置停机缩小窗口（见 `LocalGoServer`）。真鉴权需在
`mobile/` 封装层加随机令牌校验并重编 AAR——这也依赖上面
补齐封装源码，属同一发布阻断项。
