package com.xthlove.flymemusic.ui

import com.xthlove.flymemusic.data.ExtraApi
import com.xthlove.flymemusic.data.PlaylistSummary
import com.xthlove.flymemusic.data.Track

/** QQ 榜单/歌单入口，实现见 data/ExtraApi。 */
object ExtraSources {
    suspend fun qqToplists(): List<PlaylistSummary> = ExtraApi.qqToplists()
    suspend fun qqPlaylistDetail(id: String): Pair<PlaylistSummary, List<Track>> =
        ExtraApi.qqPlaylistDetail(id)

    // B站/Hi歌已下线。以下两个空实现仅为兼容歌单迁移页的旧调用点
    // （该页不在本次改动范围内），迁移页清掉对应目标音源后即可删除。
    @Deprecated("B站音源已下线")
    suspend fun searchBilibili(query: String, count: Int = 20): List<Track> = emptyList()
    @Deprecated("Hi歌音源已下线")
    suspend fun searchHigequ(query: String, count: Int = 20): List<Track> = emptyList()
}
