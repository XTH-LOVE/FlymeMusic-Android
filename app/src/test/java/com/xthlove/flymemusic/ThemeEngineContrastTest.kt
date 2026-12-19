package com.xthlove.flymemusic

import androidx.compose.ui.graphics.Color
import com.xthlove.flymemusic.data.THEME_PACK_IDS
import com.xthlove.flymemusic.data.THEME_STYLE_IDS
import com.xthlove.flymemusic.ui.DSH_THEME_STYLES
import com.xthlove.flymemusic.ui.DshAccent
import com.xthlove.flymemusic.ui.DshAccents
import com.xthlove.flymemusic.ui.DshThemePacks
import com.xthlove.flymemusic.ui.NeutralTones
import com.xthlove.flymemusic.ui.Oklch
import com.xthlove.flymemusic.ui.THEME_STYLES
import com.xthlove.flymemusic.ui.contrastChecks
import com.xthlove.flymemusic.ui.contrastRatio
import com.xthlove.flymemusic.ui.hueDistance
import com.xthlove.flymemusic.ui.themeStyleById
import com.xthlove.flymemusic.ui.validateThemeStyle
import com.xthlove.flymemusic.ui.validateThemeStyleId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主题系统批次 1 对比度与推导测试（dsh-Go MIT 配色移植）。
 *
 * 口径：新配色/主题包/动态推导的全部关键角色 ≥4.5:1
 * （三档文字对底/卡/inset、强调对底、警示对底、选中与
 * 强调前景）。数值与 Python 镜像脚本自查一致（见批次报告）。
 */
class ThemeEngineContrastTest {

    private fun assertAllContrastPass(
        name: String,
        colors: com.xthlove.flymemusic.ui.FlymeColors,
        min: Double = 4.5,
    ) {
        contrastChecks(colors).forEach { check ->
            assertTrue(
                "$name ${check.name} 对比度 ${check.ratio} < $min",
                check.ratio >= min,
            )
        }
    }

    @Test
    fun sixAccentsContrastPassLightAndDark() {
        DshAccents.presets.forEach { accent ->
            val style = themeStyleById(DshAccents.themeId(accent))
            assertEquals(DshAccents.themeId(accent), style.id)
            assertAllContrastPass(accent.label + "浅色", style.light)
            assertAllContrastPass(accent.label + "深色", style.dark)
            // 浅色主色白字、深色主色深墨字（原值口径）
            assertTrue(contrastRatio(Color.White, accent.seed) >= 4.5)
            assertTrue(
                contrastRatio(accent.onSeedDark, accent.seedDark) >= 7.0,
            )
        }
    }

    @Test
    fun fiveThemePacksContrastPassLightAndDark() {
        DshThemePacks.builtIns.forEach { pack ->
            val style = themeStyleById(pack.themeId)
            assertEquals(pack.themeId, style.id)
            assertAllContrastPass(pack.name + "浅色", style.light)
            assertAllContrastPass(pack.name + "深色", style.dark)
        }
    }

    @Test
    fun customHueSweepContrastPass() {
        var hue = 0f
        while (hue < 360f) {
            val style = themeStyleById("dsh-custom", customHue = hue)
            assertEquals("dsh-custom", style.id)
            assertAllContrastPass("自定义色相$hue 浅色", style.light)
            assertAllContrastPass("自定义色相$hue 深色", style.dark)
            hue += 5f
        }
    }

    @Test
    fun wallpaperSeedSamplesContrastPass() {
        // 高饱和/近灰/近黑/近白等极端壁纸 seed 都要钳到达标
        val seeds = listOf(
            Color(0xFF2456E6), Color(0xFFE62E2E), Color(0xFFF2C200),
            Color(0xFF808080), Color(0xFF101010), Color(0xFFF5F5F5),
            Color(0xFF00A896),
        )
        seeds.forEach { seed ->
            val style = themeStyleById(
                "dsh-wallpaper", wallpaperSeed = seed,
            )
            assertEquals("dsh-wallpaper", style.id)
            assertAllContrastPass("壁纸$seed 浅色", style.light)
            assertAllContrastPass("壁纸$seed 深色", style.dark)
        }
        // 取不到壁纸 seed 时如实判不合格，不冒充
        assertNotNull(validateThemeStyleId("dsh-wallpaper"))
        assertEquals(
            com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID,
            themeStyleById("dsh-wallpaper", wallpaperSeed = null).id,
        )
    }

    @Test
    fun derivePreservesHueAndCapsChroma() {
        val pick = Color(0xFF2456E6)
        val accent = DshAccent.derive(pick)
        val seedOklch = Oklch.fromColor(accent.seed)
        assertTrue(
            hueDistance(seedOklch.h, Oklch.fromColor(pick).h) < 2.0,
        )
        assertTrue(seedOklch.c <= DshAccent.MAX_CHROMA + 0.01)
        assertTrue(contrastRatio(Color.White, accent.seed) >= 4.5)
        assertTrue(
            contrastRatio(accent.onSeedDark, accent.seedDark) >= 4.5,
        )
    }

    @Test
    fun neutralRetintPreservesLightness() {
        // 中性色阶转色相只动色相/彩度，明度不动 → 对比度同档
        val mist = NeutralTones.defaults
        val amber = NeutralTones.of(tintHue = 75.0, tintChroma = 0.75)
        assertEquals(
            Oklch.fromColor(mist.ink).l,
            Oklch.fromColor(amber.ink).l, 0.01,
        )
        assertEquals(
            Oklch.fromColor(mist.mist).l,
            Oklch.fromColor(amber.mist).l, 0.01,
        )
        assertEquals(
            Oklch.fromColor(mist.night).l,
            Oklch.fromColor(amber.night).l, 0.01,
        )
    }

    @Test
    fun allStaticThemesPassThemeGuard() {
        // 空气大圆角 + 六配色 + 五主题包全部过守卫；其他自有五主题已删
        assertEquals(11, DSH_THEME_STYLES.size)
        assertEquals(12, THEME_STYLES.size)
        assertEquals("air", THEME_STYLES.first().id)
        assertEquals("air", com.xthlove.flymemusic.data.DEFAULT_THEME_STYLE_ID)
        THEME_STYLES.forEach { style ->
            assertNull(
                "主题 ${style.id} 未过 ThemeGuard",
                validateThemeStyle(style),
            )
            assertNull(validateThemeStyleId(style.id))
            // 明暗分离：每套都自带浅深变体且标记自洽
            assertTrue(!style.light.dark && style.dark.dark)
            assertTrue(!style.forcedDark)
        }
        assertNull(validateThemeStyleId("dsh-custom", customHue = 120f))
        assertNotNull(validateThemeStyleId("no-such-theme"))
    }

    @Test
    fun storeIdsCoverAllThemes() {
        // Store 合法名单必须覆盖全部主题 id，防自愈误杀新主题
        THEME_STYLES.forEach { style ->
            assertTrue(style.id in THEME_STYLE_IDS)
        }
        assertTrue("dsh-custom" in THEME_STYLE_IDS)
        assertTrue("dsh-wallpaper" in THEME_STYLE_IDS)
        assertEquals(
            DshThemePacks.builtIns.map { it.themeId }.toSet(),
            THEME_PACK_IDS.toSet(),
        )
    }
}
