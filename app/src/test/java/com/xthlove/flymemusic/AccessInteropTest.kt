package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.PlaylistIO
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.fontScaleFactor
import com.xthlove.flymemusic.data.simpleContentAllowed
import com.xthlove.flymemusic.ui.sceneRunHeartZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 互导/无障碍/简化/跑步心率纯逻辑测试。 */
class AccessInteropTest {

    private fun track(name: String, artist: String = "歌手") = Track(
        id = "1", name = name, artists = listOf(artist),
        album = "专辑", source = "netease", durationMs = 200_000,
    )

    @Test
    fun csvRoundTripWithQuotedCommas() {
        val tracks = listOf(
            track("歌,名\"带引号\"", "歌手,甲"),
            track("普通歌", "歌手乙"),
        )
        val csv = PlaylistIO.playlistToCsv(tracks)
        val entries = PlaylistIO.parseCsv(csv)
        assertEquals(2, entries.size)
        assertEquals("歌,名\"带引号\"", entries[0].name)
        assertEquals("歌手,甲", entries[0].artist)
        assertEquals("netease", entries[0].source)
        assertEquals("1", entries[0].id)
        assertEquals(200L, entries[0].durationSec)
    }

    @Test
    fun csvChineseHeaderAndNoHeader() {
        val withHeader = PlaylistIO.parseCsv("歌名,歌手\n江南,林俊杰\n")
        assertEquals(1, withHeader.size)
        assertEquals("江南", withHeader[0].name)
        assertEquals("林俊杰", withHeader[0].artist)
        val noHeader = PlaylistIO.parseCsv("江南,林俊杰\n")
        assertEquals("江南", noHeader[0].name)
    }

    @Test
    fun linkParseKugouKuwoAndId() = runBlocking {
        assertEquals(
            PlaylistIO.ParsedLink("kugou", "12345"),
            PlaylistIO.parseLink("https://www.kugou.com/yy/special/single/12345.html"),
        )
        assertEquals(
            PlaylistIO.ParsedLink("kuwo", "678"),
            PlaylistIO.parseLink("分享歌单 https://www.kuwo.cn/playlist_detail/678 好听"),
        )
        assertEquals(
            PlaylistIO.ParsedLink("qq", "999"),
            PlaylistIO.linkFromId("qq", "999"),
        )
        assertNull(PlaylistIO.linkFromId("qq", "abc"))
        assertNull(PlaylistIO.linkFromId("migu", "123"))
    }

    @Test
    fun matchReportTextListsUnmatched() {
        val report = PlaylistIO.MatchReport(
            "测试歌单", 3, 2, listOf("《x》歌手：没搜到"),
        )
        val text = report.toText()
        assertTrue(text.contains("共 3 首，成功 2 首，未匹配 1 首"))
        assertTrue(text.contains("1. 《x》歌手：没搜到"))
    }

    @Test
    fun simpleFilterKeywords() {
        assertFalse(simpleContentAllowed(track("夜店DJ版"), filterOn = true))
        assertTrue(simpleContentAllowed(track("夜店DJ版"), filterOn = false))
        assertTrue(simpleContentAllowed(track("小星星", "儿歌"), filterOn = true))
    }

    @Test
    fun fontScaleLevels() {
        assertEquals(1.0f, fontScaleFactor(0), 0.001f)
        assertEquals(1.45f, fontScaleFactor(3), 0.001f)
        assertEquals(1.45f, fontScaleFactor(99), 0.001f)
    }

    @Test
    fun heartZones() {
        assertEquals("热身区" to 140, sceneRunHeartZone(90))
        assertEquals("有氧区" to 165, sceneRunHeartZone(130))
        assertEquals("高强度区" to 195, sceneRunHeartZone(185))
    }
}
