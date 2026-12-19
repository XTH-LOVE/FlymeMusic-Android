# Flyme Music 主题包格式（schema 1）

主题包是一个 zip 文件，在 App「设置 → 主题风格 → 我的主题包 → 导入主题包」里导入。
导入先预览（真渲染预览卡），确认后才安装；颜色会过对比度校验，文字看不清的包会被拒绝或自动钳制。

## zip 里只能放这些文件

| 路径 | 必需 | 说明 |
|---|---|---|
| `manifest.json` | 是 | 主题定义，见下 |
| `preview.png` / `preview.jpg` / `preview.webp` | 否 | 预览图，导入预览时展示 |
| `assets/<名字>.png\|jpg\|webp` | 否 | 空状态图等资产，名字小写字母/数字/._- |
| `README.md` | 否 | 说明文字（App 不展示） |

限额：zip ≤ 8MB、条目 ≤ 32 个、解压总大小 ≤ 16MB、manifest ≤ 256KB、单图 ≤ 4MB、
图片边长 16–4096px 且总像素 ≤ 1600 万。路径穿越（`../`、绝对路径、反斜杠）、重复条目、
扩展名与图片内容不一致都会整包拒绝。

## manifest.json 字段

除 `schema` / `id` / `name` 外全部可选；出现不认识的字段会整包拒绝。

| 字段 | 类型 | 说明 |
|---|---|---|
| `schema` | 整数 | 固定 `1` |
| `id` | 字符串 | `user-` 开头，小写字母/数字/连字符，如 `user-my-theme` |
| `name` | 字符串 | 主题名，≤40 字 |
| `nameEn` | 字符串 | 英文名，≤60 字 |
| `desc` | 字符串 | 一句话描述，≤160 字 |
| `author` | 字符串 | 作者，≤60 字 |
| `version` | 字符串 | `x.y.z`，默认 `1.0.0` |
| `extends` | 字符串 | 继承的内置主题 id，见下 |
| `palette` | 对象 | 配色，见下 |
| `surfaces` | 对象 | 材质规格 |
| `typography` | 对象 | 字体规格 |
| `shapes` | 对象 | 形状规格 |
| `components` | 对象 | 组件规格 |
| `emptyState` | 对象 | 空状态样式 |
| `preview` | 字符串 | 预览图路径，如 `preview.png` |

### extends：继承内置主题覆写

只能继承内置主题，不能继承别的用户包：

- 原六主题：`air` `stream` `dot` `lab` `paper` `cast`
- 六配色：`dsh-mist` `dsh-daiqing` `dsh-dusk` `dsh-turquoise` `dsh-amber` `dsh-graphite`
- 五主题包：`pack-paper` `pack-bamboo-celadon` `pack-terminal-noir` `pack-sakura-card` `pack-amber-cafe`

继承后你写什么盖什么，没写的沿用基底（逐字段合并）。
不写 `extends` 时以雾蓝 seed + 默认规格为底。

### palette

| 字段 | 说明 |
|---|---|
| `seed` | 强调色种子 `#RRGGBB` 或 `#AARRGGBB`，整套明暗色阶由此推导 |
| `seedDark` | 深色强调色（可选，不写自动推导） |
| `tintHue` | 中性色染色色相 0–360 |
| `tintChroma` | 中性色彩度倍数 0–1.5 |
| `glowOpacity` | 背景光晕强度 0–1 |
| `light` / `dark` | 明/暗细粒度颜色覆写，字段见下 |

`light` / `dark` 可覆写的颜色字段（值都是 `#RRGGBB` / `#AARRGGBB`）：
`backdropTop` `backdropBottom` `glowPrimary` `glowSecondary` `surface` `onSurface`
`onSurfaceVariant` `outline` `outlineVariant` `primary` `onPrimary` `primaryContainer`
`onPrimaryContainer` `userBubble` `onUserBubble` `assistantBubble` `onAssistantBubble`
`codeWellBg` `codeWellHeader` `codeWellFg` `codeWellBorder` `link` `heading` `rule`
`userBubbleBorder` `assistantBorder` `composerFill` `composerBorder` `sendButton`
`onSendButton` `inlineCodeBg` `inlineCodeFg` `patternInk` `cardFill` `chromeFill`
`sheetFill` `hairline` `textTertiary` `success` `warning` `danger` `info`
`syntaxKeyword` `syntaxString` `syntaxNumber` `syntaxComment` `syntaxFunction` `syntaxType`

注意：文字与强调角色在映射时会做对比度钳制（小字 ≥4.5:1），写得太浅/太深会被沿明度拉到达标，色相不变。

### surfaces / typography / shapes / components

字段与内置主题包规格一致，数值范围与枚举在导入时严格校验，越界整包拒绝。
常用几项：

- `surfaces.preset`：`glass` / `paper` / `outlined` / `elevated` / `minimal`
  （`paper`、`outlined` 为平面语言：无阴影无光晕渐变）
- `surfaces.pattern`：`none` / `grain` / `waves` / `grid` / `dots`
- `typography.headingFont` / `readingFont` / `uiFont`：`system` / `serif` / `mono`
- `typography.headingScale` / `readingScale`：0.8–1.4
- `shapes.cornerScale`：圆角倍数 0.3–1.8；`shapes.cardRadius`：卡片圆角 dp 0–64
- `components.sendButtonShape`：`circle` / `squircle` / `square`

完整字段表以 `app/src/main/java/com/xthlove/flymemusic/ui/ThemePack.kt` 的解析代码为准。

### emptyState

| 字段 | 说明 |
|---|---|
| `style` | `line`（默认线条画）/ `dots` 点阵 / `rings` 同心环 / `wave` 波纹 / `none` 无图 |
| `title` / `hint` | 装饰副行文案（不覆盖各页自己的空状态标题） |
| `image` | `assets/` 下图片路径，优先于 style 展示 |

## 示例：继承落樱手账，只换种子色和圆角

```json
{
  "schema": 1,
  "id": "user-my-sakura",
  "name": "我的落樱",
  "desc": "落樱手账换个更沉的玫红",
  "author": "我",
  "version": "1.0.0",
  "extends": "pack-sakura-card",
  "palette": {
    "seed": "#9E3D63",
    "light": { "backdropBottom": "#FBF0F4" }
  },
  "shapes": { "cornerScale": 1.45 },
  "emptyState": { "style": "dots", "title": "还没有歌，先去发现页逛逛" }
}
```

把 `manifest.json`（和可选的 `preview.png`、`assets/`）打成 zip 即可分享；
对方导入预览确认后安装。App 内已安装的包也能一键分享/导出成同样的 zip。
