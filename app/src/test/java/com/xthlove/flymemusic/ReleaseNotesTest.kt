package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.cleanReleaseNotes
import org.junit.Assert.assertEquals
import org.junit.Test

/** Release 说明 Markdown 轻量清洗回归测试（只去符号、留文字）。 */
class ReleaseNotesTest {

    @Test
    fun headingsBoldAndLists() {
        val raw = """
            ## 更新内容
            - **修复** 播放闪退
            * 新增 `一起听` 入口
            1. 第一项保留编号
        """.trimIndent()
        assertEquals(
            "更新内容\n· 修复 播放闪退\n· 新增 一起听 入口\n1. 第一项保留编号",
            cleanReleaseNotes(raw),
        )
    }

    @Test
    fun linksImagesAndHtml() {
        val raw = "详见 [官网](https://example.com) ![截图](https://example.com/a.png)\n" +
            "第一行<br>第二行 <b>加粗</b>"
        assertEquals(
            "详见 官网 截图\n第一行\n第二行 加粗",
            cleanReleaseNotes(raw),
        )
    }

    @Test
    fun fenceQuoteRuleAndTable() {
        val raw = """
            > 重要提示
            ---
            ```kotlin
            val x = 1
            ```
            | 版本 | 说明 |
            | --- | --- |
            | 0.3.0 | 大更新 |
        """.trimIndent()
        assertEquals(
            "重要提示\nval x = 1\n版本 · 说明\n0.3.0 · 大更新",
            cleanReleaseNotes(raw),
        )
    }

    @Test
    fun keepsPlainTextAndUnderscores() {
        // 纯文本原样；snake_case 下划线不被当斜体吃掉
        assertEquals(
            "修复 flyme_music 闪退\n\n第二段",
            cleanReleaseNotes("修复 flyme_music 闪退\n\n\n\n第二段\n"),
        )
        assertEquals("", cleanReleaseNotes("  \n "))
    }

    @Test
    fun idempotent() {
        val once = cleanReleaseNotes("## 标题\n- **加粗** 与 [链接](https://e.com)")
        assertEquals(once, cleanReleaseNotes(once))
    }
}
