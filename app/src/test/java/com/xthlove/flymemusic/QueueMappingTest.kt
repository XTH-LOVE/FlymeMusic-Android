package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.TrackIdentity
import com.xthlove.flymemusic.player.QueueMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 「点一首歌播放另一首 / 点的位置跟放的不一致」映射回归测试。
 * 覆盖：去重后点击、重复曲目点第二份、筛选/分页后点击、
 * 展示列表刷新后点击、随机模式点击、窗口子集 mediaId 对回队列。
 */
class QueueMappingTest {

    private fun track(id: String, source: String = "netease", name: String = "歌$id") =
        Track(id = id, name = name, artists = listOf("歌手"), album = "", source = source)

    @Test
    fun dedupedListClickResolvesClickedTrack() {
        // 搜索「全部」合并三源后 distinctBy{key} 去重，展示的是去重后列表
        val a = track("1"); val b = track("2"); val aDup = track("1")
        val c = track("3", source = "qq")
        val shown = listOf(a, b, aDup, c).distinctBy { it.key }
        assertEquals(3, shown.size)
        // 点展示列表第 3 行（c），必须定位到 c 本人
        val idx = QueueMapping.resolveClickedIndex(shown, shown[2], hintIndex = 2)
        assertEquals(2, idx)
        assertEquals(c.key, shown[idx].key)
    }

    @Test
    fun duplicateTrackSecondCopyStaysSecond() {
        // 歌单里同一首收录两份，点第二份不能跳回第一份
        val first = track("9", name = "同一首")
        val mid = track("10")
        val second = track("9", name = "同一首")
        val queue = listOf(first, mid, second)
        assertEquals(2, QueueMapping.resolveClickedIndex(queue, second, hintIndex = 2))
        assertEquals(0, QueueMapping.resolveClickedIndex(queue, first, hintIndex = 0))
        // 下发 ExoPlayer 的 mediaId 两份不同，窗口对回时精确到第二份
        val idSecond = QueueMapping.mediaIdFor(2, second)
        assertNotEquals(QueueMapping.mediaIdFor(0, first), idSecond)
        assertEquals(2, QueueMapping.indexForMediaId(queue, idSecond))
        assertEquals(0, QueueMapping.indexForMediaId(
            queue, QueueMapping.mediaIdFor(0, first)))
    }

    @Test
    fun sharedKeyDifferentSongsResolveByPosition() {
        // QQ 无 songid 时多首 id="0" 共用 key：靠对象身份+位置区分
        val x = track("0", source = "qq", name = "甲")
        val y = track("0", source = "qq", name = "乙")
        val z = track("0", source = "qq", name = "丙")
        val queue = listOf(x, y, z)
        assertEquals(x.key, y.key)
        assertEquals(1, QueueMapping.resolveClickedIndex(queue, y, hintIndex = 1))
        assertEquals(2, QueueMapping.indexForMediaId(
            queue, QueueMapping.mediaIdFor(2, z)))
    }

    @Test
    fun filteredAndPagedClickResolvesClickedTrack() {
        // 筛选（只留网易）+ 分页（第二页）后点行：下标只对展示子集有效，
        // 定位必须认被点的 Track 本体
        val all = (1..30).map {
            track(it.toString(), source = if (it % 3 == 0) "qq" else "netease")
        }
        val filtered = all.filter { it.source == "netease" }
        val page2 = filtered.drop(10).take(10)
        val clicked = page2[3]
        val idx = QueueMapping.resolveClickedIndex(page2, clicked, hintIndex = 3)
        assertEquals(clicked.key, page2[idx].key)
        // 即使拿筛选前的大列表当队列，也能定位到同一首
        val idxInAll = QueueMapping.resolveClickedIndex(all, clicked)
        assertEquals(clicked.key, all[idxInAll].key)
    }

    @Test
    fun refreshedListClickStillPlaysClickedSong() {
        // 点击前列表被刷新成新实例（封面补齐/换一批）：hint 位置同 key 保位；
        // 被点歌曲已不在新列表时返回 -1，调用方单播它，绝不凑另一首
        val old = listOf(track("1"), track("2"), track("3"))
        val clicked = old[1]
        val refreshed = listOf(track("1"), track("2"), track("3"))
        assertEquals(1, QueueMapping.resolveClickedIndex(refreshed, clicked, hintIndex = 1))
        val swapped = listOf(track("7"), track("8"))
        assertEquals(-1, QueueMapping.resolveClickedIndex(swapped, clicked, hintIndex = 1))
    }

    @Test
    fun snapshotIsImmuneToSourceListMutation() {
        // 自建歌单 tracks 是 MutableList：入队后外部删歌不能让队列移位
        val source = mutableListOf(track("1"), track("2"), track("3"))
        val queue = QueueMapping.snapshot(source)
        source.removeAt(0)
        assertEquals(3, queue.size)
        assertEquals("netease:2", queue[1].key)
    }

    @Test
    fun shuffleClickPlaysClickedAndNextIsNeverCurrent() {
        // 随机模式下点哪首播哪首：定位与模式无关
        val queue = (1..8).map { track(it.toString()) }
        val clicked = queue[5]
        assertEquals(5, QueueMapping.resolveClickedIndex(queue, clicked, hintIndex = 5))
        // 随机下一首永不等于当前（确定性种子扫一遍）
        for (seed in 0 until 200) {
            val next = QueueMapping.shuffleNextIndex(8, 5, Random(seed))
            assertTrue(next in queue.indices && next != 5)
        }
        assertEquals(0, QueueMapping.shuffleNextIndex(1, 0, Random(1)))
        assertEquals(-1, QueueMapping.shuffleNextIndex(0, -1, Random(1)))
    }

    @Test
    fun windowMediaIdMapsBackAndLegacyFallsBack() {
        val queue = (1..6).map { track(it.toString()) }
        // 预加载窗口子集 [3,4,5]（队列下标 2,3,4）逐个对回完整队列
        for (i in 2..4) {
            assertEquals(i, QueueMapping.indexForMediaId(
                queue, QueueMapping.mediaIdFor(i, queue[i])))
        }
        // 队列已换、下标处 key 对不上时按 key 找，不硬认下标
        val other = listOf(track("4"), track("5"), track("6"))
        assertEquals(0, QueueMapping.indexForMediaId(
            other, QueueMapping.mediaIdFor(3, queue[3])))
        // 旧格式 mediaId（无 #下标）按 key 首个匹配兜底
        assertEquals(3, QueueMapping.indexForMediaId(queue, queue[3].key))
        assertEquals(queue[3].key,
            QueueMapping.trackKeyOfMediaId(QueueMapping.mediaIdFor(3, queue[3])))
        assertEquals(queue[3].key, QueueMapping.trackKeyOfMediaId(queue[3].key))
        assertEquals(-1, QueueMapping.indexForMediaId(queue, "netease:不存在"))
    }

    @Test
    fun sharedKeyRefreshedListDoesNotResolveToOtherSong() {
        // 真机残留路径：QQ 多首共用 qq:0，列表刷新后 hint 位置
        // 已是另一首共用 key 的歌——绝不能认它，必须返回 -1
        // 让调用方单播被点的那首
        val clicked = track("0", source = "qq", name = "甲")
        val refreshed = listOf(
            track("0", source = "qq", name = "乙"),
            track("0", source = "qq", name = "丙"),
        )
        assertEquals(-1,
            QueueMapping.resolveClickedIndex(refreshed, clicked, hintIndex = 0))
        // 同名同歌手的新实例（封面补齐刷新）仍能定位
        val sameSongNewInstance = listOf(
            track("0", source = "qq", name = "乙"),
            track("0", source = "qq", name = "甲"),
        )
        assertEquals(1, QueueMapping.resolveClickedIndex(
            sameSongNewInstance, clicked, hintIndex = 0))
    }

    @Test
    fun sameQueueRejectsDifferentSongsSharingKey() {
        // 两份不同的 QQ 搜索结果全是 qq:0：裸 key 会误判同队列、
        // playQueue 复用旧队列，点新列表第 2 首播旧列表第 2 首
        val oldQueue = listOf(
            track("0", source = "qq", name = "旧一"),
            track("0", source = "qq", name = "旧二"),
        )
        val newList = listOf(
            track("0", source = "qq", name = "新一"),
            track("0", source = "qq", name = "新二"),
        )
        assertTrue(!QueueMapping.isSameQueue(oldQueue, newList))
        // 同一批歌的新实例仍是同队列（随机历史不误清）
        val refreshed = listOf(
            track("0", source = "qq", name = "旧一"),
            track("0", source = "qq", name = "旧二"),
        )
        assertTrue(QueueMapping.isSameQueue(oldQueue, refreshed))
    }

    @Test
    fun mediaIdFingerprintSurvivesQueueMutation() {
        // 队列删掉队首后旧 item 下标过期：下标处恰好是共用 key
        // 的另一首时，靠指纹找真身，不能认错位那首
        val a = track("0", source = "qq", name = "甲")
        val b = track("0", source = "qq", name = "乙")
        val c = track("0", source = "qq", name = "丙")
        val mediaIdOfC = QueueMapping.mediaIdFor(2, c)
        val mutated = listOf(b, c) // 删了甲，丙从下标 2 变 1
        assertEquals(1, QueueMapping.indexForMediaId(mutated, mediaIdOfC))
        // 真身已不在队列：返回 -1，绝不退回裸 key 认乙
        assertEquals(-1,
            QueueMapping.indexForMediaId(listOf(a, b), mediaIdOfC))
        assertTrue(QueueMapping.mediaIdMatches(c, mediaIdOfC))
        assertTrue(!QueueMapping.mediaIdMatches(b, mediaIdOfC))
    }

    @Test
    fun sameQueueDetectionByContent() {
        val a = listOf(track("1"), track("2"))
        val b = listOf(track("1"), track("2"))
        val c = listOf(track("2"), track("1"))
        assertTrue(QueueMapping.isSameQueue(a, b))
        assertTrue(!QueueMapping.isSameQueue(a, c))
    }

    @Test
    fun identityKeyAndDistinctSameSongKeepSharedKeySongs() {
        val x = track("0", source = "qq", name = "甲")
        val y = track("0", source = "qq", name = "乙")
        val xDup = track("0", source = "qq", name = "甲")
        // 共用 qq:0 的不同歌身份键不同，真重复才同键
        assertNotEquals(
            TrackIdentity.identityKey(x), TrackIdentity.identityKey(y))
        assertEquals(
            TrackIdentity.identityKey(x), TrackIdentity.identityKey(xDup))
        assertEquals("netease:1", TrackIdentity.identityKey(track("1")))
        // 搜索去重不塌首：三首共用 key 保留两首不同的
        val deduped = TrackIdentity.distinctSameSong(listOf(x, y, xDup))
        assertEquals(listOf("甲", "乙"), deduped.map { it.name })
    }
}
