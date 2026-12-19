package com.xthlove.flymemusic

import com.xthlove.flymemusic.player.CarMediaIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 车机浏览树 mediaId 编解码 / 分页 / 语音 query 清洗回归测试。 */
class CarMediaIdsTest {

    @Test
    fun encodeDecodeRoundTrip() {
        val id = CarMediaIds.encodeTrack(
            CarMediaIds.savedNode("netease", "12345"), 7, "netease:999",
        )
        val parsed = CarMediaIds.decodeTrack(id)
        assertEquals("saved:netease:12345", parsed?.node)
        assertEquals(7, parsed?.index)
        assertEquals("netease:999", parsed?.trackKey)
    }

    @Test
    fun playAllAndShuffleIndexes() {
        val all = CarMediaIds.decodeTrack(
            CarMediaIds.encodeTrack(
                CarMediaIds.FAVORITES, CarMediaIds.INDEX_PLAY_ALL, "",
            ),
        )
        assertEquals(CarMediaIds.INDEX_PLAY_ALL, all?.index)
        val shuffle = CarMediaIds.decodeTrack(
            CarMediaIds.encodeTrack(
                CarMediaIds.FAVORITES, CarMediaIds.INDEX_SHUFFLE_ALL, "",
            ),
        )
        assertEquals(CarMediaIds.INDEX_SHUFFLE_ALL, shuffle?.index)
    }

    @Test
    fun decodeRejectsFolderAndGarbage() {
        assertNull(CarMediaIds.decodeTrack(CarMediaIds.ROOT))
        assertNull(CarMediaIds.decodeTrack("t|favorites|notanumber|netease:1"))
        assertNull(CarMediaIds.decodeTrack(""))
    }

    @Test
    fun paging() {
        val list = (0 until 10).toList()
        assertEquals(listOf(0, 1, 2), CarMediaIds.pageOf(list, 0, 3))
        assertEquals(listOf(9), CarMediaIds.pageOf(list, 3, 3))
        assertEquals(emptyList<Int>(), CarMediaIds.pageOf(list, 4, 3))
        assertEquals(list, CarMediaIds.pageOf(list, 0, 0))
        assertEquals(emptyList<Int>(), CarMediaIds.pageOf(list, 1, 0))
    }

    @Test
    fun rootIdForLibraryParams() {
        assertEquals(
            CarMediaIds.ROOT_RECENT,
            CarMediaIds.rootIdFor(isRecent = true, isOffline = false, isSuggested = false),
        )
        assertEquals(
            CarMediaIds.ROOT_OFFLINE,
            CarMediaIds.rootIdFor(isRecent = false, isOffline = true, isSuggested = false),
        )
        assertEquals(
            CarMediaIds.ROOT_SUGGESTED,
            CarMediaIds.rootIdFor(isRecent = false, isOffline = false, isSuggested = true),
        )
        assertEquals(
            CarMediaIds.ROOT,
            CarMediaIds.rootIdFor(isRecent = false, isOffline = false, isSuggested = false),
        )
        // 多标志同时为真：recent > offline > suggested
        assertEquals(
            CarMediaIds.ROOT_RECENT,
            CarMediaIds.rootIdFor(isRecent = true, isOffline = true, isSuggested = true),
        )
        assertEquals(
            CarMediaIds.ROOT_OFFLINE,
            CarMediaIds.rootIdFor(isRecent = false, isOffline = true, isSuggested = true),
        )
    }

    @Test
    fun cleanVoiceQuery() {
        assertEquals("周杰伦 晴天", CarMediaIds.cleanVoiceQuery("播放周杰伦的晴天"))
        assertEquals("晴天", CarMediaIds.cleanVoiceQuery("我想听晴天"))
        assertEquals("晴天", CarMediaIds.cleanVoiceQuery("晴天"))
        // 歌名本身带「的」且无歌手前缀时不乱拆（多个「的」保留原样）
        assertEquals(
            "我的歌我的梦", CarMediaIds.cleanVoiceQuery("我的歌我的梦"),
        )
    }
}
