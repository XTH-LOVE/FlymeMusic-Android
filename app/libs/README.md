# app/libs 说明

## gomusic.aar / gomusic-sources.jar

- **是什么**：内嵌本地音乐服务，由 Go 项目
  [go-music-api](https://github.com/guohuiyuan/go-music-api)
  （作者 guohuiyuan，含其底层库 music-lib）经 gomobile bind
  编译为 Android AAR（arm64-v8a），App 需要本地音源时按需
  在本机回环地址拉起，闲置自动停机。
- **许可证**：GNU Affero General Public License v3.0
  （AGPL-3.0）。许可证全文见
  [`docs/licenses/AGPL-3.0.txt`](../../docs/licenses/AGPL-3.0.txt)。
- **对应源代码获取**：依据 AGPL-3.0 你有权获取该组件的对应
  源代码（含移动端封装 mobile/ 修改）。获取渠道、应包含内容
  与当前补齐状态（封装源码与上游精确提交尚待入仓，属发布
  阻断项）见
  [`docs/AGPL_CORRESPONDING_SOURCE.md`](../../docs/AGPL_CORRESPONDING_SOURCE.md)；
  在补齐前可发邮件至 2678049088@qq.com 索取。
- **担保**：该组件按「现状」提供，不附带任何担保（见 AGPL-3.0
  第 15、16 条）。

App 内「我的 → 开源许可」页有同一说明的摘要版。
