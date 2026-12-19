package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.Track
import com.xthlove.flymemusic.plugin.LxCrypto
import com.xthlove.flymemusic.plugin.LxHttp
import com.xthlove.flymemusic.plugin.LxProtocol
import com.xthlove.flymemusic.plugin.LxScriptMeta
import com.xthlove.flymemusic.plugin.LxScriptRecord
import com.xthlove.flymemusic.plugin.LxSourceDef
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/** LX 自定义音源协议纯逻辑测试：元数据/inited/musicInfo/结果解析/加密/域名校验。 */
class LxProtocolTest {

    @Test
    fun metaParseFromHeader() {
        val script = """
            /**
             * @name 测试音源
             * @description 一个说明
             * @version 2.1.0
             * @author 某人
             * @homepage https://example.com
             */
            const { EVENT_NAMES } = globalThis.lx
        """.trimIndent()
        val meta = LxScriptMeta.parse(script, "fallback")
        assertEquals("测试音源", meta.name)
        assertEquals("一个说明", meta.description)
        assertEquals("2.1.0", meta.version)
        assertEquals("某人", meta.author)
        assertEquals("https://example.com", meta.homepage)
        assertEquals("fallback", LxScriptMeta.parse("no meta", "fallback").name)
    }

    @Test
    fun initedSourcesParse() {
        val data = JSONObject(
            """
            {"sources":{
              "wy":{"name":"网易云","type":"music","actions":["musicUrl","lyric","pic","search","bogus"],"qualitys":["128k","320k","flac"]},
              "tx":{"name":"QQ","type":"music","actions":["musicUrl"],"qualitys":["128k"]},
              "ad":{"name":"广告","type":"other","actions":[],"qualitys":[]}
            }}
            """.trimIndent(),
        )
        val sources = LxSourceDef.parseInited(data)
        assertEquals(2, sources.size)
        val wy = sources.first { it.key == "wy" }
        assertEquals(listOf("musicUrl", "lyric", "pic", "search"), wy.actions)
        assertTrue(wy.supports("lyric"))
        assertFalse(sources.first { it.key == "tx" }.supports("lyric"))
        assertTrue(LxSourceDef.parseInited(null).isEmpty())
        assertTrue(LxSourceDef.parseInited(JSONObject()).isEmpty())
    }

    @Test
    fun qualityPick() {
        val q = listOf("128k", "320k", "flac")
        assertEquals("flac", LxProtocol.pickQuality(999, q))
        assertEquals("320k", LxProtocol.pickQuality(320, q))
        assertEquals("128k", LxProtocol.pickQuality(192, q)) // 只降不升
        assertEquals("128k", LxProtocol.pickQuality(128, q))
        assertEquals("128k", LxProtocol.pickQuality(999, listOf("128k")))
        assertEquals("flac24bit", LxProtocol.pickQuality(999, listOf("flac24bit", "flac")))
        assertEquals("320k", LxProtocol.pickQuality(320, emptyList()))
        // 声明档全高于请求档：无候选，绝不升档
        assertEquals("", LxProtocol.pickQuality(128, listOf("320k", "flac")))
        assertEquals("", LxProtocol.pickQuality(192, listOf("320k")))
    }

    @Test
    fun musicInfoMapping() {
        val track = Track(
            id = "123", name = "歌", artists = listOf("甲", "乙"), album = "专辑",
            source = "netease", urlId = "123", durationMs = 210_000,
            coverUrl = "https://example.com/c.jpg", albumId = "9",
        )
        val info = LxProtocol.musicInfo(track, "wy", listOf("128k", "flac"))
        assertEquals("歌", info.optString("name"))
        assertEquals("甲 / 乙", info.optString("singer"))
        assertEquals("wy", info.optString("source"))
        assertEquals("123", info.optString("songmid"))
        assertEquals("03:30", info.optString("interval"))
        assertEquals(2, info.optJSONArray("types")!!.length())
        assertNotNull(info.optJSONObject("_types")!!.optJSONObject("flac"))
    }

    @Test
    fun musicInfoKeepsExtraPrivateFields() {
        val track = Track(
            id = "m1", name = "歌", artists = listOf("甲"), album = "",
            source = "lx:lxabc:wy", urlId = "m1",
            extra = """{"songmid":"m1","hash":"ABC123","copyrightId":"77"}""",
        )
        val info = LxProtocol.musicInfo(track, "wy", listOf("128k"))
        assertEquals("ABC123", info.optString("hash"))
        assertEquals("77", info.optString("copyrightId"))
    }

    @Test
    fun resultParsing() {
        assertEquals(
            "https://example.com/a.mp3",
            LxProtocol.parseMusicUrl("https://example.com/a.mp3"),
        )
        assertEquals(
            "https://example.com/b.mp3",
            LxProtocol.parseMusicUrl(JSONObject().put("url", "https://example.com/b.mp3")),
        )
        assertNull(LxProtocol.parseMusicUrl(""))
        assertNull(LxProtocol.parseMusicUrl("file:///etc/passwd"))
        assertNull(LxProtocol.parseMusicUrl(null))

        val lyric = LxProtocol.parseLyric(
            JSONObject().put("lyric", "[00:01.00]词").put("tlyric", "[00:01.00]译"),
        )
        assertEquals("[00:01.00]词", lyric!!.lyric)
        assertEquals("[00:01.00]译", lyric.tlyric)
        assertNull(LxProtocol.parseLyric(JSONObject()))
        assertEquals(
            "[00:01.00]词",
            LxProtocol.lxlyricToLrc("[00:01.00]<0,500>词"),
        )
    }

    @Test
    fun searchResultsToTracks() {
        val arr = JSONArray(
            """
            [{"name":"歌一","singer":"甲 / 乙","albumName":"专","interval":"03:30",
              "img":"https://example.com/1.jpg","songmid":"s1","source":"wy"},
             {"name":"","songmid":"bad"},
             {"name":"歌二","singer":"丙","songmid":"s2"}]
            """.trimIndent(),
        )
        val tracks = LxProtocol.parseSearchResults(arr, "lxabc", "wy")
        assertEquals(2, tracks.size)
        assertEquals("lx:lxabc:wy", tracks[0].source)
        assertEquals("自定义音源", tracks[0].sourceLabel)
        assertEquals(listOf("甲", "乙"), tracks[0].artists)
        assertEquals(210_000L, tracks[0].durationMs)
        assertTrue(tracks[0].extra.contains("s1"))
        assertEquals(
            "lxabc" to "wy",
            LxProtocol.parseLxTrackSource("lx:lxabc:wy"),
        )
        assertNull(LxProtocol.parseLxTrackSource("netease"))
    }

    @Test
    fun staticHostsAndScriptShape() {
        val script = "request('https://api.example.com/x'); fetch('http://cdn.test.cn/a')"
        assertEquals(
            listOf("api.example.com", "cdn.test.cn"),
            LxProtocol.staticHosts(script),
        )
        assertTrue(LxProtocol.hasHttpHost(script))
        assertTrue(LxProtocol.looksLikeLxScript("send(EVENT_NAMES.inited, {})"))
        assertFalse(LxProtocol.looksLikeLxScript("console.log(1)"))
    }

    @Test
    fun privateHostBlocked() {
        listOf(
            "localhost", "foo.localhost", "nas.local", "router.lan",
            "127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.0.1",
            "172.31.255.255", "169.254.1.1", "0.0.0.0", "::1", "fe80::1",
        ).forEach { assertTrue(it, LxHttp.isPrivateHost(it)) }
        listOf(
            "music.163.com", "api.example.com", "172.32.0.1", "8.8.8.8",
            "192.169.1.1",
        ).forEach { assertFalse(it, LxHttp.isPrivateHost(it)) }
        assertEquals("example.com", LxHttp.validateUrl("https://example.com/x.js"))
        assertTrue(
            runCatching { LxHttp.validateUrl("file:///etc/passwd") }.isFailure,
        )
        assertTrue(
            runCatching { LxHttp.validateUrl("http://127.0.0.1:8080/") }.isFailure,
        )
    }

    @Test
    fun privateHostNumericVariantsBlocked() {
        listOf(
            // 数字 IP 变体（inet_aton 语义）
            "2130706433", "0x7f000001", "0177.0.0.1", "127.1",
            "127.0.1", "0x7f.1", "3232235521", // 192.168.0.1
            // IPv4-mapped / NAT64 / 未指定 / 组播 / 保留段
            "::ffff:127.0.0.1", "::ffff:192.168.1.1", "::",
            "64:ff9b::a9fe:a9fe", "ff02::1", "fd00::1",
            "224.0.0.1", "240.0.0.1", "255.255.255.255",
            "192.0.0.1", "198.18.0.1", "198.51.100.1",
            "203.0.113.1", "2001:db8::1", "100.64.0.1",
            "localhost.", "nas.local.", "printer.home.arpa",
        ).forEach { assertTrue(it, LxHttp.isPrivateHost(it)) }
        listOf(
            "8.8.8.8", "1.1.1.1", "223.5.5.5", "2606:4700:4700::1111",
            "music.163.com", "example.com.",
        ).forEach { assertFalse(it, LxHttp.isPrivateHost(it)) }
        // userinfo 混淆与尾随点内网都拒绝
        assertTrue(
            runCatching {
                LxHttp.validateUrl("https://example.com@127.0.0.1/")
            }.isFailure,
        )
        assertTrue(
            runCatching {
                LxHttp.validateUrl("http://2130706433:8080/")
            }.isFailure,
        )
        assertEquals(
            "example.com",
            LxHttp.validateUrl("https://example.com./x.js"),
        )
    }

    @Test
    fun cryptoUtils() {
        assertEquals("5d41402abc4b2a76b9719d911017c592", LxCrypto.md5("hello"))
        // AES-128-ECB 已知向量：key=0123456789abcdef, data=hello world hello!
        val key = "0123456789abcdef".toByteArray()
        val encrypted = LxCrypto.aesEncrypt(
            "hello world hello!".toByteArray(), "aes-128-ecb", key, ByteArray(0),
        )
        assertEquals(32, encrypted.size)
        val cbc = LxCrypto.aesEncrypt(
            "data".toByteArray(), "aes-128-cbc", key,
            "abcdef0123456789".toByteArray(),
        )
        assertEquals(16, cbc.size)
        assertEquals(16, LxCrypto.randomBytes(16).size)
        assertEquals(
            "68656c6c6f",
            LxCrypto.bufToString("hello".toByteArray(), "hex"),
        )
        assertEquals(
            "hello",
            String(LxCrypto.bufferFrom("aGVsbG8=", "base64")),
        )
        val original = "歌词歌词歌词".toByteArray()
        assertEquals(
            String(original),
            String(LxCrypto.zlibInflate(LxCrypto.zlibDeflate(original))),
        )
        // 桥 JSON 入口
        val resp = JSONObject(
            LxCrypto.callSync("""{"op":"md5","data":"hello"}"""),
        )
        assertTrue(resp.optBoolean("ok"))
        assertEquals("5d41402abc4b2a76b9719d911017c592", resp.optString("value"))
        val bad = JSONObject(LxCrypto.callSync("""{"op":"nope"}"""))
        assertFalse(bad.optBoolean("ok"))
        // base64 往返（aesEncrypt 经桥）
        val payload = JSONObject()
            .put("op", "aesEncrypt")
            .put("dataB64", Base64.getEncoder().encodeToString("x".toByteArray()))
            .put("mode", "aes-128-ecb")
            .put("keyB64", Base64.getEncoder().encodeToString(key))
            .put("ivB64", "")
        assertTrue(JSONObject(LxCrypto.callSync(payload.toString())).optBoolean("ok"))
    }

    @Test
    fun recordJsonRoundTripAndScore() {
        val record = LxScriptRecord(
            id = "lx1", meta = LxScriptMeta(name = "源", version = "1"),
            origin = "文件 · a.js", sha256 = "abc", sizeBytes = 10,
            enabled = true, order = 2, installedAt = 123,
            sources = listOf(
                LxSourceDef("wy", "网易云", listOf("musicUrl"), listOf("128k")),
            ),
            successEwma = 0.9, samples = 10, recentHosts = listOf("example.com"),
        )
        val back = LxScriptRecord.fromJson(record.toJson())
        assertEquals(record, back)
        val worse = record.copy(successEwma = 0.1)
        assertTrue(record.score() < worse.score())
        val cooling = record.copy(cooldownUntil = System.currentTimeMillis() + 60_000)
        assertTrue(cooling.inCooldown())
        assertTrue(cooling.score() > record.score())
    }

    @Test
    fun platformKeyMappingAndAliases() {
        assertEquals("netease", LxProtocol.platformOfKey("wy"))
        assertEquals("qq", LxProtocol.platformOfKey("tx"))
        assertEquals("qq", LxProtocol.platformOfKey("qq"))
        assertEquals("kugou", LxProtocol.platformOfKey("kg"))
        assertEquals("kuwo", LxProtocol.platformOfKey("kw"))
        assertEquals("migu", LxProtocol.platformOfKey("mg"))
        assertNull(LxProtocol.platformOfKey("custom"))
        assertTrue(LxProtocol.keyMatches("qq", "tx"))
        assertTrue(LxProtocol.keyMatches("tx", "qq"))
        assertTrue(LxProtocol.keyMatches("wy", "wy"))
        assertFalse(LxProtocol.keyMatches("wy", "tx"))
        assertFalse(LxProtocol.keyMatches("custom", "wy"))
    }

    @Test
    fun musicInfoPlatformIdFields() {
        // QQ：id=数字 songid、songmid=mid、albumMid 来自 picId
        val qq = Track(
            id = "12345", name = "歌", artists = listOf("甲"), album = "专",
            source = "qq", picId = "albummid1", urlId = "midabc",
        )
        val qqInfo = LxProtocol.musicInfo(qq, "tx", listOf("320k"))
        assertEquals("midabc", qqInfo.optString("songmid"))
        assertEquals("12345", qqInfo.optString("id"))
        assertEquals("歌", qqInfo.optString("songName"))
        assertEquals("albummid1", qqInfo.optString("albumMid"))
        // 酷狗：hash 兜底为曲目 id；咪咕：copyrightId 兜底为 id
        val kg = Track(
            id = "ABCDEF0123", name = "歌", artists = listOf("甲"),
            album = "", source = "kugou",
        )
        assertEquals(
            "ABCDEF0123",
            LxProtocol.musicInfo(kg, "kg", listOf("320k")).optString("hash"),
        )
        val mg = Track(
            id = "6001", name = "歌", artists = listOf("甲"),
            album = "", source = "migu",
        )
        assertEquals(
            "6001",
            LxProtocol.musicInfo(mg, "mg", listOf("320k"))
                .optString("copyrightId"),
        )
    }

    @Test
    fun disabledKeysRoundTrip() {
        val record = LxScriptRecord(
            id = "lx1", meta = LxScriptMeta(name = "源"), origin = "文件",
            sha256 = "abc", sizeBytes = 10, enabled = true, order = 0,
            installedAt = 1, disabledKeys = setOf("kg"),
        )
        val back = LxScriptRecord.fromJson(record.toJson())
        assertEquals(setOf("kg"), back.disabledKeys)
        assertFalse(back.isSubEnabled("kg"))
        assertTrue(back.isSubEnabled("wy"))
        // 别名键同样算关掉
        assertFalse(record.copy(disabledKeys = setOf("qq")).isSubEnabled("tx"))
    }

    @Test
    fun searchResultsHashAndCopyrightFallback() {
        val arr = JSONArray(
            """
            [{"name":"酷狗歌","singer":"甲","hash":"HASH1"},
             {"name":"咪咕歌","singer":"乙","copyrightId":"CR2"}]
            """.trimIndent(),
        )
        val tracks = LxProtocol.parseSearchResults(arr, "lxabc", "kg")
        assertEquals(2, tracks.size)
        assertEquals("HASH1", tracks[0].id)
        assertEquals("CR2", tracks[1].id)
    }

    @Test
    fun sampleScriptFollowsProtocolShape() {
        // 自写示例脚本随包在 assets，协议关键字齐全且不含第三方源地址
        val candidates = listOf(
            File("src/main/assets/lx/sample-source.js"),
            File("app/src/main/assets/lx/sample-source.js"),
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("示例脚本文件应存在", file)
        val text = file!!.readText()
        assertTrue(text.contains("EVENT_NAMES.inited"))
        assertTrue(text.contains("EVENT_NAMES.request"))
        assertTrue(text.contains("'musicUrl'"))
        assertTrue(text.contains("'lyric'"))
        assertTrue(text.contains("'pic'"))
        assertTrue(text.contains("'search'"))
        assertTrue(LxProtocol.staticHosts(text).all { it == "example.com" })
        val meta = LxScriptMeta.parse(text, "")
        assertTrue(meta.name.contains("示例"))
    }
}
