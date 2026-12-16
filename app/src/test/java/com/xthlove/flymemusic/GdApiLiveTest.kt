package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.GdApi
import com.xthlove.flymemusic.data.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用 App 同一套 GdApi 代码实发 GD 请求（本机网络可达时运行）。 */
class GdApiLiveTest {
    private val api = GdApi(baseProvider = { "https://music-api.gdstudio.xyz/api.php" })

    @Test
    fun neteaseSearchAndStreamUrl() = runBlocking {
        val results = api.search("netease", "童话镇 暗杠", 1, 10)
        println("search results=" + results.map { it.name to it.urlId })
        assertTrue("网易搜索应有结果", results.isNotEmpty())

        // 装机失败的歌单条目形态：只有歌曲 id、封面直链、无 url_id 字段
        val tonghuazhen = Track(
            id = "413829859", name = "童话镇", artists = listOf("暗杠"),
            album = "童话镇", source = "netease", durationMs = 250_000,
        )
        val url = api.streamUrl(tonghuazhen, 320)
        println("童话镇 streamUrl host=" + java.net.URL(url).host)
        assertTrue(url.startsWith("http"))

        val boli = Track(
            id = "3382908505", name = "玻璃", artists = listOf("Gareth.T"),
            album = "玻璃", source = "netease", durationMs = 185_000,
        )
        val url2 = api.streamUrl(boli, 320)
        println("玻璃 streamUrl host=" + java.net.URL(url2).host)
        assertTrue(url2.startsWith("http"))
        println("diagnostic:\n" + GdApi.lastDiagnostic)
    }
}
