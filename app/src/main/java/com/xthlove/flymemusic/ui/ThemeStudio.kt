package com.xthlove.flymemusic.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.min
import kotlin.random.Random

/**
 * 主题工作室（批次 2）：自己调一套配色保存成用户主题包。
 *
 * - seed 编辑走 OKLCH 三轴（色相/彩度/明度），与 ThemeEngine
 *   推导同一把尺子：拖动实时预览，整套明暗 token 现推，
 *   对比度守卫自动钳制（彩度超过引擎上限 0.13 会收敛，
 *   页面如实说明，不假装能调出荧光色）
 * - 圆角/字阶档位映射主题包 shapes.cornerScale 与
 *   typography.headingScale/readingScale
 * - 撤销/重做：离散动作（模板/随机/档位）与滑杆松手各记
 *   一步，拖动过程不刷屏历史，上限 50 步
 * - 模板：六配色 + 五主题包的 seed 一键起步
 * - 随机和谐配色：按和谐色相规则（类似/互补/分裂互补/
 *   三角色/四角色）在色环上取一组色相，主色做 seed，
 *   其余色相展示为候选、点哪个换哪个
 * - 保存：拼 schema 1 manifest 走与导入相同的严格解析 +
 *   ThemeGuard 校验 + 安装路径（ui/ThemePack.kt），
 *   保存后立即应用；之后可在主题页分享/导出/删除
 */

private data class StudioState(
    val hue: Float = 267f,
    val chroma: Float = 0.11f,
    val lightness: Float = 0.53f,
    val cornerIndex: Int = 1,
    val typeIndex: Int = 1,
    val name: String = "我的配色",
)

private val CORNER_LEVELS = listOf(
    "硬朗" to 0.5, "标准" to 1.0, "圆润" to 1.25, "超圆" to 1.5,
)
private val TYPE_LEVELS = listOf(
    "紧凑" to 0.92, "标准" to 1.0, "大字" to 1.12,
)

/** 和谐色相规则：规则名 → 相对主色的色相偏移（度）。 */
private val HARMONY_RULES: List<Pair<String, List<Float>>> = listOf(
    "类似" to listOf(0f, 30f, -30f, 60f),
    "互补" to listOf(0f, 180f, 150f, 210f),
    "分裂互补" to listOf(0f, 150f, 210f, 180f),
    "三角色" to listOf(0f, 120f, 240f, 60f),
    "四角色" to listOf(0f, 90f, 180f, 270f),
)

private fun normHue(h: Float): Float = ((h % 360f) + 360f) % 360f

@Composable
fun ThemeStudioPage(vm: AppViewModel) {
    val c = LocalFlyme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(StudioState()) }
    var undoStack by remember { mutableStateOf<List<StudioState>>(emptyList()) }
    var redoStack by remember { mutableStateOf<List<StudioState>>(emptyList()) }
    var dragSnapshot by remember { mutableStateOf<StudioState?>(null) }
    var previewDark by remember { mutableStateOf(c.dark) }
    var harmonyRule by remember { mutableStateOf(0) }
    var harmonyHues by remember { mutableStateOf<List<Float>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }

    fun pushHistory(prev: StudioState) {
        if (prev == state) return
        undoStack = (undoStack + prev).takeLast(50)
        redoStack = emptyList()
    }

    /** 离散动作改状态：先记一步历史。 */
    fun applyDiscrete(next: StudioState) {
        pushHistory(state)
        state = next
    }

    val seedColor = remember(state.hue, state.chroma, state.lightness) {
        Oklch(
            state.lightness.toDouble(),
            state.chroma.toDouble(),
            state.hue.toDouble(),
        ).toColor()
    }
    val previewStyle = remember(state, seedColor) {
        val spec = DshThemePack(
            originalId = "studio-preview", name = state.name,
            nameEn = state.name, desc = "工作室实时预览",
            seed = seedColor, seedDark = null,
            tintHue = state.hue.toDouble(),
            tintChroma = 0.8 * min(1.0, state.chroma / 0.1255),
            glowOpacity = 1.0,
            light = DshColorOverrides(), dark = DshColorOverrides(),
            surfaces = DshSurfaceSpec(),
            typography = DshTypographySpec(
                headingScale = TYPE_LEVELS[state.typeIndex].second,
                readingScale = TYPE_LEVELS[state.typeIndex].second,
            ),
            shapes = DshShapeSpec(
                cornerScale = CORNER_LEVELS[state.cornerIndex].second,
            ),
            components = DshComponentSpec(),
        )
        packThemeStyleAs(
            spec, "user-studio-preview",
            state.name.ifBlank { "我的配色" }, "工作室实时预览",
        )
    }

    fun save() {
        val name = state.name.trim().ifBlank { "我的配色" }
        saving = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val installed = UserThemeRegistry
                        .sync(vm.store.userThemePacksJson)
                        .map { it.manifest.id }.toSet()
                    val slugBase = name.lowercase()
                        .replace(Regex("[^a-z0-9]+"), "-")
                        .trim('-')
                        .take(32)
                    var slug = if (slugBase.length >= 3) {
                        slugBase
                    } else {
                        "custom-" +
                            (System.currentTimeMillis() % 100000000)
                                .toString(36)
                    }
                    var id = "user-$slug"
                    var suffix = 2
                    while (id in installed) {
                        id = "user-$slug-${suffix++}"
                    }
                    val raw = JSONObject().apply {
                        put("schema", 1)
                        put("id", id)
                        put("name", name)
                        put("desc", "主题工作室创作")
                        put("version", "1.0.0")
                        put("palette", JSONObject().apply {
                            put("seed", themePackColorHex(seedColor))
                            put("tintHue", state.hue.toDouble())
                            put(
                                "tintChroma",
                                0.8 * min(1.0, state.chroma / 0.1255),
                            )
                        })
                        put("shapes", JSONObject().apply {
                            put(
                                "cornerScale",
                                CORNER_LEVELS[state.cornerIndex].second,
                            )
                        })
                        put("typography", JSONObject().apply {
                            put(
                                "headingScale",
                                TYPE_LEVELS[state.typeIndex].second,
                            )
                            put(
                                "readingScale",
                                TYPE_LEVELS[state.typeIndex].second,
                            )
                        })
                        put("emptyState", JSONObject().apply {
                            put("style", "dots")
                        })
                    }
                    // 与导入同一条严格解析 + ThemeGuard 校验
                    val manifest = parseThemePackManifest(raw)
                    val resolved = resolveThemePack(manifest)
                    ThemePackIo.install(
                        context, vm.store,
                        ParsedThemePack(manifest, resolved, emptyMap()),
                    )
                    resolved
                }
            }
            saving = false
            result.onSuccess { resolved ->
                // 切换过 ThemeGuard：校验不过不落盘
                val problem = validateThemeStyle(resolved.style)
                if (problem == null) {
                    vm.store.themeStyle = resolved.manifest.id
                    vm.toast("已保存并应用「${resolved.manifest.name}」")
                } else {
                    vm.toast("已保存，但校验未过（$problem），未切换")
                }
            }.onFailure { e ->
                vm.toast(
                    (e as? ThemePackException)?.message ?: "保存失败",
                )
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp, bottom = 190.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SubPageHeader(vm, "主题工作室")
            Text(
                "拖动色相/彩度/明度实时预览整套配色（含浅深两版），" +
                    "保存后成为「我的主题包」，可以分享给别人导入。" +
                    "强调色会自动钳制对比度；彩度超过 0.13 会收敛，" +
                    "保住页面安静、文字达标。",
                style = FlymeType.caption, color = c.ink2,
            )
        }
        item {
            // 实时预览（真渲染，与安装后同一套 token）
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SegmentedControl(
                    listOf("浅色预览", "深色预览"),
                    if (previewDark) 1 else 0,
                ) { previewDark = it == 1 }
                ThemePreviewCard(
                    style = previewStyle,
                    selected = false,
                    previewDark = previewDark,
                    pressScale = 1f,
                ) { }
            }
        }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(seedColor)
                                .border(
                                    0.5.dp, c.hairline,
                                    RoundedCornerShape(10.dp),
                                ),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "种子色",
                                style = FlymeType.cardTitle, color = c.ink,
                            )
                            Text(
                                themePackColorHex(seedColor) +
                                    " · 色相 ${state.hue.toInt()}°" +
                                    " · 彩度 ${"%.3f".format(state.chroma)}" +
                                    " · 明度 ${"%.2f".format(state.lightness)}",
                                style = FlymeType.caption, color = c.ink2,
                            )
                        }
                    }
                    // 色相条：滑杆上方铺一层色环渐变找位置
                    Canvas(
                        Modifier.fillMaxWidth().height(10.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    ) {
                        drawRect(
                            Brush.horizontalGradient(
                                (0..12).map { i ->
                                    DshAccent.hueColor(i * 30.0)
                                },
                            ),
                        )
                        val x = size.width * (state.hue / 360f)
                        drawCircle(
                            Color.White, radius = 5.dp.toPx(),
                            center = Offset(x, size.height / 2),
                        )
                        drawCircle(
                            seedColor, radius = 3.5.dp.toPx(),
                            center = Offset(x, size.height / 2),
                        )
                    }
                    StudioSlider(
                        label = "色相", value = state.hue,
                        range = 0f..360f, display = "${state.hue.toInt()}°",
                        onDragStart = { dragSnapshot = state },
                        onChange = { state = state.copy(hue = it) },
                        onFinished = {
                            dragSnapshot?.let { pushHistory(it) }
                            dragSnapshot = null
                        },
                    )
                    StudioSlider(
                        label = "彩度", value = state.chroma,
                        range = 0f..0.16f,
                        display = "%.3f".format(state.chroma),
                        onDragStart = { dragSnapshot = state },
                        onChange = { state = state.copy(chroma = it) },
                        onFinished = {
                            dragSnapshot?.let { pushHistory(it) }
                            dragSnapshot = null
                        },
                    )
                    StudioSlider(
                        label = "明度", value = state.lightness,
                        range = 0.35f..0.65f,
                        display = "%.2f".format(state.lightness),
                        onDragStart = { dragSnapshot = state },
                        onChange = { state = state.copy(lightness = it) },
                        onFinished = {
                            dragSnapshot?.let { pushHistory(it) }
                            dragSnapshot = null
                        },
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StudioActionChip(
                            "撤销", enabled = undoStack.isNotEmpty(),
                        ) {
                            val prev = undoStack.last()
                            undoStack = undoStack.dropLast(1)
                            redoStack = redoStack + state
                            state = prev
                        }
                        StudioActionChip(
                            "重做", enabled = redoStack.isNotEmpty(),
                        ) {
                            val next = redoStack.last()
                            redoStack = redoStack.dropLast(1)
                            undoStack = undoStack + state
                            state = next
                        }
                    }
                }
            }
        }
        item { SectionTitle("模板起步") }
        item {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val templates = DshAccents.presets.map {
                    it.label to it.seed
                } + DshThemePacks.builtIns.map { it.name to it.seed }
                templates.forEach { (label, seed) ->
                    val o = remember(seed) { Oklch.fromColor(seed) }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .flymeClickable("用$label 模板起步") {
                                applyDiscrete(
                                    state.copy(
                                        hue = normHue(o.h.toFloat()),
                                        chroma = o.c.toFloat()
                                            .coerceIn(0f, 0.16f),
                                        lightness = o.l.toFloat()
                                            .coerceIn(0.35f, 0.65f),
                                    ),
                                )
                            }
                            .padding(6.dp),
                    ) {
                        Box(
                            Modifier.size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(seed)
                                .border(
                                    0.5.dp, c.hairline,
                                    RoundedCornerShape(14.dp),
                                ),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            label, style = FlymeType.micro, color = c.ink2,
                        )
                    }
                }
            }
        }
        item { SectionTitle("随机和谐配色") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "按色环和谐规则取一组色相：主色做种子，" +
                            "其余是候选，点任意一个换成主色。",
                        style = FlymeType.caption, color = c.ink2,
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HARMONY_RULES.forEachIndexed { i, (label, _) ->
                            val selected = i == harmonyRule
                            Box(
                                Modifier
                                    .clip(
                                        RoundedCornerShape(
                                            FlymeTokens.radiusChip,
                                        ),
                                    )
                                    .background(
                                        if (selected) c.selected else c.inset,
                                    )
                                    .flymeClickable(
                                        "和谐规则$label",
                                        role = Role.RadioButton,
                                        selected = selected,
                                    ) { harmonyRule = i }
                                    .padding(
                                        horizontal = 12.dp, vertical = 7.dp,
                                    ),
                            ) {
                                Text(
                                    label, style = FlymeType.label,
                                    color = if (selected) {
                                        c.onSelected
                                    } else {
                                        c.ink2
                                    },
                                )
                            }
                        }
                    }
                    if (harmonyHues.isNotEmpty()) {
                        Row(
                            horizontalArrangement =
                                Arrangement.spacedBy(10.dp),
                        ) {
                            harmonyHues.forEachIndexed { i, hue ->
                                val swatch = Oklch(
                                    state.lightness.toDouble(),
                                    state.chroma.toDouble(),
                                    hue.toDouble(),
                                ).toColor()
                                Column(
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .flymeClickable(
                                            "换成色相 ${hue.toInt()} 度" +
                                                if (i == 0) "（主色）" else "",
                                        ) {
                                            applyDiscrete(
                                                state.copy(hue = hue),
                                            )
                                        }
                                        .padding(4.dp),
                                ) {
                                    Box(
                                        Modifier.size(40.dp)
                                            .clip(CircleShape)
                                            .background(swatch)
                                            .border(
                                                if (i == 0) 2.dp else 0.5.dp,
                                                if (i == 0) {
                                                    c.emerald
                                                } else {
                                                    c.hairline
                                                },
                                                CircleShape,
                                            ),
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        if (i == 0) {
                                            "主色 ${hue.toInt()}°"
                                        } else {
                                            "${hue.toInt()}°"
                                        },
                                        style = FlymeType.micro,
                                        color = c.ink2,
                                    )
                                }
                            }
                        }
                    }
                    StudioActionChip("随机一组", enabled = true) {
                        val base = Random.nextFloat() * 360f
                        val hues = HARMONY_RULES[harmonyRule].second
                            .map { normHue(base + it) }
                        harmonyHues = hues
                        applyDiscrete(state.copy(hue = hues.first()))
                    }
                }
            }
        }
        item { SectionTitle("圆角与字阶") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("圆角档位", style = FlymeType.label, color = c.ink2)
                    SegmentedControl(
                        CORNER_LEVELS.map { it.first }, state.cornerIndex,
                    ) { i ->
                        applyDiscrete(state.copy(cornerIndex = i))
                    }
                    Text("字阶档位", style = FlymeType.label, color = c.ink2)
                    SegmentedControl(
                        TYPE_LEVELS.map { it.first }, state.typeIndex,
                    ) { i ->
                        applyDiscrete(state.copy(typeIndex = i))
                    }
                }
            }
        }
        item { SectionTitle("保存") }
        item {
            FlymeCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = state.name,
                        onValueChange = {
                            state = state.copy(name = it.take(40))
                        },
                        label = { Text("主题名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Box(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
                            .background(c.selected)
                            .flymeClickable(
                                "保存为我的主题包并应用",
                                enabled = !saving,
                            ) { save() }
                            .padding(vertical = 13.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (saving) "保存中…" else "保存为我的主题包并应用",
                            style = FlymeType.label,
                            fontWeight = FontWeight.SemiBold,
                            color = c.onSelected,
                        )
                    }
                    Text(
                        "保存后出现在主题页「我的主题包」，可分享 zip " +
                            "给别人导入，也可随时删除。",
                        style = FlymeType.caption, color = c.ink3,
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onDragStart: () -> Unit,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    val c = LocalFlyme.current
    var dragging by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = FlymeType.label, color = c.ink2)
        Slider(
            value = value,
            onValueChange = {
                if (!dragging) {
                    dragging = true
                    onDragStart()
                }
                onChange(it)
            },
            onValueChangeFinished = {
                dragging = false
                onFinished()
            },
            valueRange = range,
            modifier = Modifier.weight(1f),
        )
        Text(
            display, style = FlymeType.label, color = c.ink2,
            modifier = Modifier.width(52.dp),
        )
    }
}

@Composable
private fun StudioActionChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalFlyme.current
    Box(
        Modifier
            .clip(RoundedCornerShape(FlymeTokens.radiusChip))
            .background(if (enabled) c.inset else c.inset.copy(alpha = 0.4f))
            .flymeClickable(label, enabled = enabled) { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            label, style = FlymeType.label,
            color = if (enabled) c.ink else c.ink3,
        )
    }
}
