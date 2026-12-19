package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.FavEntry
import com.xthlove.flymemusic.data.FavoritesSync
import com.xthlove.flymemusic.data.PlayEvent
import com.xthlove.flymemusic.data.PlaylistEntry
import com.xthlove.flymemusic.data.PlaylistsSync
import com.xthlove.flymemusic.data.PlaylistSummary
import com.xthlove.flymemusic.data.SavedEntry
import com.xthlove.flymemusic.data.SettingsSync
import com.xthlove.flymemusic.data.StatsSync
import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.data.UserPlaylist
import com.xthlove.flymemusic.data.mergeFavorites
import com.xthlove.flymemusic.data.mergePlaylists
import com.xthlove.flymemusic.data.mergeSettings
import com.xthlove.flymemusic.data.mergeStats
import com.xthlove.flymemusic.data.AccountProfile
import com.xthlove.flymemusic.data.boundTo
import com.xthlove.flymemusic.data.parseSettingsSync
import com.xthlove.flymemusic.data.validateRemoteSection
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 账号云同步冲突合并纯逻辑测试（0.4.0）。 */
class AccountSyncMergeTest {

    private fun track(id: String) = Track(
        id = id, name = "歌$id", artists = listOf("歌手"),
        album = "", source = "netease",
    )

    @Test
    fun favoritesUnionAndTombstone() {
        val now = 1_000_000_000L
        val local = FavoritesSync(
            entries = listOf(FavEntry(track("1"), now - 100)),
            removed = mapOf("netease:2" to now - 50),
            updatedAt = now - 50,
        )
        val remote = FavoritesSync(
            entries = listOf(
                FavEntry(track("2"), now - 200),
                FavEntry(track("3"), now - 10),
            ),
            updatedAt = now - 10,
        )
        val merged = mergeFavorites(local, remote, now)
        // 并集保留 1、3；2 的删除墓碑晚于加入，不被复活
        assertEquals(
            listOf("netease:3", "netease:1"),
            merged.entries.map { it.track.key },
        )
    }

    @Test
    fun favoritesReAddAfterDeleteWins() {
        val now = 1_000_000_000L
        val merged = mergeFavorites(
            FavoritesSync(
                entries = listOf(FavEntry(track("1"), now - 10)),
                updatedAt = now - 10,
            ),
            FavoritesSync(
                removed = mapOf("netease:1" to now - 100),
                updatedAt = now - 100,
            ),
            now,
        )
        assertEquals(1, merged.entries.size)
    }

    @Test
    fun playlistsUnionTracksAndNewerName() {
        val now = 1_000_000_000L
        val local = PlaylistsSync(
            playlists = listOf(
                PlaylistEntry(
                    UserPlaylist(
                        "u1", "新名字",
                        mutableListOf(track("1"), track("2")), now - 500,
                    ),
                    updatedAt = now - 100,
                ),
            ),
            saved = listOf(
                SavedEntry(
                    PlaylistSummary("9", "在线歌单", "", source = "qq"),
                    now - 100,
                ),
            ),
            updatedAt = now - 100,
        )
        val remote = PlaylistsSync(
            playlists = listOf(
                PlaylistEntry(
                    UserPlaylist(
                        "u1", "旧名字",
                        mutableListOf(track("2"), track("3")), now - 500,
                    ),
                    updatedAt = now - 200,
                ),
                PlaylistEntry(
                    UserPlaylist("u2", "另一台的歌单", mutableListOf(), now - 400),
                    updatedAt = now - 200,
                ),
            ),
            savedRemoved = mapOf("qq:9" to now - 50),
            updatedAt = now - 50,
        )
        val merged = mergePlaylists(local, remote, now)
        assertEquals(2, merged.playlists.size)
        val u1 = merged.playlists.first { it.playlist.id == "u1" }
        assertEquals("新名字", u1.playlist.name)
        assertEquals(
            listOf("netease:1", "netease:2", "netease:3"),
            u1.playlist.tracks.map { it.key },
        )
        // 已收藏歌单被另一台删除（墓碑更新），不复活
        assertTrue(merged.saved.isEmpty())
    }

    @Test
    fun statsUnionTakesLargerDurationAndClear() {
        val event = { at: Long, ms: Long ->
            PlayEvent("netease:1", "歌", "歌手", "netease", at, ms)
        }
        val merged = mergeStats(
            StatsSync(
                events = listOf(event(1000, 30_000), event(2000, 10_000)),
                updatedAt = 2000,
            ),
            StatsSync(
                events = listOf(event(1000, 180_000), event(3000, 5_000)),
                updatedAt = 3000,
            ),
        )
        assertEquals(3, merged.events.size)
        assertEquals(180_000L, merged.events.first { it.at == 1000L }.durationMs)

        val cleared = mergeStats(
            StatsSync(events = listOf(event(5000, 1000)), clearedAt = 4000),
            StatsSync(events = listOf(event(1000, 1000), event(6000, 1000))),
        )
        assertEquals(listOf(5000L, 6000L), cleared.events.map { it.at })
    }

    @Test
    fun settingsLastWriteWinsWithUnion() {
        val merged = mergeSettings(
            SettingsSync(
                values = mapOf("qualityBr" to 320, "gapless" to true),
                updatedAt = 200,
            ),
            SettingsSync(
                values = mapOf("qualityBr" to 128, "lyricScale" to 1.2),
                updatedAt = 100,
            ),
        )
        assertEquals(320, merged.values["qualityBr"])
        assertEquals(true, merged.values["gapless"])
        assertEquals(1.2, merged.values["lyricScale"])
        assertEquals(200L, merged.updatedAt)
    }

    @Test
    fun remoteSettingsWhitelistFiltered() {
        val payload = JSONObject()
            .put("updatedAt", 123)
            .put(
                "values",
                JSONObject()
                    .put("darkMode", "dark")
                    .put("goMusicToken", "should-not-land")
                    .put("consentVersion", 99),
            )
        val parsed = parseSettingsSync(payload, setOf("darkMode"))
        assertEquals(mapOf("darkMode" to "dark"), parsed.values)
    }

    @Test
    fun profileBoundToUser() {
        val mine = AccountProfile(nickname = "我", userId = "u1")
        assertTrue(mine.boundTo("u1"))
        assertFalse(mine.boundTo("u2")) // 换账号不串昵称头像
        assertFalse(AccountProfile(nickname = "旧缓存").boundTo("u1"))
        assertFalse(mine.boundTo(""))
    }

    @Test
    fun remotePayloadValidationRejectsCorruption() {
        // 完好的收藏段放行
        val good = JSONObject()
            .put("v", 1).put("updatedAt", 100)
            .put(
                "items",
                org.json.JSONArray().put(
                    JSONObject().put("addedAt", 90).put(
                        "track",
                        JSONObject().put("id", "1").put("name", "歌"),
                    ),
                ),
            )
            .put("removed", JSONObject())
        assertNull(validateRemoteSection("favorites", good))

        // items 不是数组：旧版按空收藏合并再回写会洗掉云端
        val badItems = JSONObject()
            .put("v", 1).put("updatedAt", 100)
            .put("items", "oops").put("removed", JSONObject())
        assertNotNull(validateRemoteSection("favorites", badItems))

        // 缺 updatedAt / 未来版本一律中止，不按旧结构洗数据
        assertNotNull(
            validateRemoteSection(
                "stats",
                JSONObject().put("v", 1)
                    .put("clearedAt", 0)
                    .put("events", org.json.JSONArray()),
            ),
        )
        assertNotNull(
            validateRemoteSection(
                "settings",
                JSONObject().put("v", 2).put("updatedAt", 1)
                    .put("values", JSONObject()),
                setOf("darkMode"),
            ),
        )

        // 设置值类型损坏（嵌套对象）中止；非白名单键不中止
        assertNotNull(
            validateRemoteSection(
                "settings",
                JSONObject().put("v", 1).put("updatedAt", 1).put(
                    "values",
                    JSONObject().put("darkMode", JSONObject()),
                ),
                setOf("darkMode"),
            ),
        )
        assertNull(
            validateRemoteSection(
                "settings",
                JSONObject().put("v", 1).put("updatedAt", 1).put(
                    "values",
                    JSONObject().put("darkMode", "dark")
                        .put("unknownFutureKey", JSONObject()),
                ),
                setOf("darkMode"),
            ),
        )
    }
}
