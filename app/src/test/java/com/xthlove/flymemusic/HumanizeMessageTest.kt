package com.xthlove.flymemusic

import com.xthlove.flymemusic.ui.humanizeUserMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 人话翻译防误伤口径：歌名含数字不翻译，技术报错才翻译。 */
class HumanizeMessageTest {

    @Test
    fun songNameWith403IsNotTranslated() {
        assertEquals(
            "正在播放《403 Forbidden 之歌》",
            humanizeUserMessage("正在播放《403 Forbidden 之歌》"),
        )
        assertEquals(
            "已从队列移除《500 Miles》",
            humanizeUserMessage("已从队列移除《500 Miles》"),
        )
        assertEquals(
            "已导入歌单「HTTP 500 精选」12 首",
            humanizeUserMessage("已导入歌单「HTTP 500 精选」12 首"),
        )
    }

    @Test
    fun bareNumberInChineseMessageIsNotTranslated() {
        assertEquals("已下载 403 首", humanizeUserMessage("已下载 403 首"))
        assertEquals("共 500 首", humanizeUserMessage("共 500 首"))
    }

    @Test
    fun httpStatusWithContextIsTranslated() {
        val out = humanizeUserMessage("播放失败：HTTP 403")
        assertTrue(out.contains("播放失败"))
        assertFalse(out.contains("403"))
        assertTrue(humanizeUserMessage("HTTP 500").contains("服务暂时不可用"))
        assertTrue(humanizeUserMessage("429 Too Many Requests").contains("太频繁"))
        assertTrue(humanizeUserMessage("403").contains("拒绝"))
    }

    @Test
    fun technicalExceptionsAreTranslated() {
        assertTrue(
            humanizeUserMessage("java.net.UnknownHostException: Unable to resolve host")
                .contains("连不上网络"),
        )
        assertTrue(
            humanizeUserMessage("导出失败：java.io.IOException: Broken pipe")
                .contains("导出失败"),
        )
        assertFalse(
            humanizeUserMessage("SocketTimeoutException: timeout").contains("Exception"),
        )
    }

    @Test
    fun internalTermsDoNotReachUser() {
        assertEquals("聚合解析通道暂时不可用", humanizeUserMessage("GD 接口暂时不可用"))
        assertFalse(humanizeUserMessage("Meting 接口失败").contains("Meting"))
        assertFalse(humanizeUserMessage("Supabase 同步失败").contains("Supabase"))
        assertEquals("识曲密钥已保存", humanizeUserMessage("AudD token 已保存"))
        assertFalse(humanizeUserMessage("Open-Meteo 请求失败").contains("Open-Meteo"))
    }

    @Test
    fun blankUsesFallback() {
        assertEquals("兜底", humanizeUserMessage(null, "兜底"))
        assertEquals("兜底", humanizeUserMessage("  ", "兜底"))
    }
}
