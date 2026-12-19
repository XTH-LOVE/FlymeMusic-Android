package com.xthlove.flymemusic

import com.xthlove.flymemusic.data.accountDisplayId
import com.xthlove.flymemusic.data.accountUsernameOf
import com.xthlove.flymemusic.data.filterUsernameInput
import com.xthlove.flymemusic.data.normalizedUsername
import com.xthlove.flymemusic.data.parseMailerAutoconfirm
import com.xthlove.flymemusic.data.passwordError
import com.xthlove.flymemusic.data.passwordStrength
import com.xthlove.flymemusic.data.syntheticEmailForUsername
import com.xthlove.flymemusic.data.usernameError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用户名账号（合成邮箱映射）纯逻辑测试。 */
class UsernameAccountTest {

    @Test
    fun usernameValidation() {
        // 旧版名字照常合法（老账号兼容）
        assertNull(usernameError("abc"))
        assertNull(usernameError("A_b_123"))
        assertNull(usernameError("a".repeat(20)))
        assertNull(usernameError("___"))
        assertNull(usernameError("_foo_"))
        // 放宽后：中文、短名、长名、常用标点都可起
        assertNull(usernameError("中文名"))
        assertNull(usernameError("小"))
        assertNull(usernameError("小明同学"))
        assertNull(usernameError("a"))
        assertNull(usernameError("ab"))
        assertNull(usernameError("a".repeat(24)))
        assertNull(usernameError("a-b"))
        assertNull(usernameError("a.b"))
        assertNull(usernameError("小明·同学"))
        assertNull(usernameError("小明2026"))
        assertNull(usernameError("O'Brien"))
        // 不合法：空、超长、空格/@ 等符号、纯标点、标点开头结尾
        assertTrue(usernameError("") != null)
        assertTrue(usernameError("   ") != null)
        assertTrue(usernameError("a".repeat(25)) != null)
        assertTrue(usernameError("a b") != null)
        assertTrue(usernameError("a@b") != null)
        assertTrue(usernameError("a/b") != null)
        assertTrue(usernameError("---") != null)
        assertTrue(usernameError("__") != null)
        assertTrue(usernameError("-abc") != null)
        assertTrue(usernameError("abc-") != null)
        assertTrue(usernameError(".abc") != null)
        assertTrue(usernameError("小明·") != null)
    }

    @Test
    fun usernameTooLongForEmailLocalPart() {
        // 中文一字 3 字节，编码进邮箱前缀（≤64 字符）后
        // 12 个汉字可以、13 个超限，要给人话错误而不是云端报错
        assertNull(usernameError("汉".repeat(12)))
        val error = usernameError("汉".repeat(13))
        assertTrue(error != null && error.contains("太长"))
        // 24 个汉字字数没超 24，但编码超限，同样拦下
        assertTrue(usernameError("汉".repeat(24)) != null)
        // 混合长名同理
        assertTrue(usernameError("小明".repeat(7)) != null)
    }

    @Test
    fun usernameNormalizedLowercase() {
        assertEquals("foo_bar", normalizedUsername("  Foo_Bar "))
        assertEquals("小明abc", normalizedUsername(" 小明ABC "))
        assertEquals("a-b", normalizedUsername("A-B"))
        assertNull(normalizedUsername("a@b"))
        assertNull(normalizedUsername(""))
    }

    @Test
    fun filterUsernameInputKeepsAllowedChars() {
        assertEquals("小明_1", filterUsernameInput("小 明@_1"))
        assertEquals("a-b·c", filterUsernameInput("a-b·c"))
        assertEquals("a".repeat(24), filterUsernameInput("a".repeat(30)))
        assertEquals("", filterUsernameInput(" @/ "))
    }

    @Test
    fun passwordValidationAndStrength() {
        assertTrue(passwordError("12345") != null)
        assertNull(passwordError("123456"))
        assertTrue(passwordError("a".repeat(73)) != null)
        assertEquals(0, passwordStrength("12345").first)
        assertEquals(0, passwordStrength("abcdef").first)
        assertTrue(passwordStrength("Abcdef123456!xyz").first >= 2)
    }

    @Test
    fun syntheticEmailMappingLegacyUnchanged() {
        // 旧版名字映射原样，老账号邮箱不变、能继续登录
        assertEquals(
            "foo@users.flyme-music.app", syntheticEmailForUsername("foo"),
        )
        assertEquals(
            "foo_bar@users.flyme-music.app",
            syntheticEmailForUsername("Foo_Bar"),
        )
        assertEquals(
            "___@users.flyme-music.app", syntheticEmailForUsername("___"),
        )
        assertEquals(
            "foo", accountUsernameOf("foo@users.flyme-music.app"),
        )
        assertNull(accountUsernameOf("foo@example.com"))
        assertEquals("@foo", accountDisplayId("foo@users.flyme-music.app"))
        assertEquals("foo@example.com", accountDisplayId("foo@example.com"))
    }

    @Test
    fun syntheticEmailMappingEncodedRoundTrip() {
        val names = listOf(
            "中文名", "小", "小明·同学", "小明2026", "a", "ab",
            "a-b", "a.b", "a".repeat(21), "a".repeat(24),
            "u-abc", "o'brien", "汉".repeat(12),
        )
        for (name in names) {
            val email = syntheticEmailForUsername(name)
            assertTrue("应能映射: $name", email != null)
            val local = email!!.substringBefore('@')
            // 前缀必须是合法邮箱前缀：u- + base32hex，≤64 字符
            assertTrue(local, local.startsWith("u-"))
            assertTrue(local, local.length <= 64)
            assertTrue(
                local,
                local.all { it in 'a'..'z' || it in '0'..'9' || it == '-' },
            )
            assertTrue(email.endsWith("@users.flyme-music.app"))
            // 解码还原显示名（含大小写规范化后的名字）
            assertEquals(name, accountUsernameOf(email))
            assertEquals("@$name", accountDisplayId(email))
        }
        // 不分大小写：同名不同大小写映射到同一账号
        assertEquals(
            syntheticEmailForUsername("小明ABC"),
            syntheticEmailForUsername("小明abc"),
        )
        assertEquals(
            "小明abc",
            accountUsernameOf(syntheticEmailForUsername("小明ABC")!!),
        )
        // 字面叫 u-xxxx 的名字与编码结果不撞车
        assertFalse(
            syntheticEmailForUsername("u-abc") ==
                syntheticEmailForUsername("中文名"),
        )
        // 不合法名字不给映射
        assertNull(syntheticEmailForUsername("a@b"))
        assertNull(syntheticEmailForUsername("汉".repeat(13)))
    }

    @Test
    fun accountUsernameOfRejectsForgedEncoding() {
        // u- 后面不是合法 base32hex：原样返回，不硬解
        assertEquals(
            "u-!!!", accountUsernameOf("u-!!!@users.flyme-music.app"),
        )
        // 编码内容是旧版名字（本该走原样映射）：不冒充该用户
        val forged = syntheticEmailForUsername("中文名")!!
        assertEquals("中文名", accountUsernameOf(forged))
        assertEquals(
            "u-foo", accountUsernameOf("u-foo@users.flyme-music.app"),
        )
        assertNull(accountUsernameOf("@users.flyme-music.app"))
    }

    @Test
    fun parseMailerAutoconfirmSettings() {
        // 当前项目实测响应形态：mailer_autoconfirm=false 开着确认
        assertEquals(
            false,
            parseMailerAutoconfirm(
                """{"disable_signup":false,"mailer_autoconfirm":false}""",
            ),
        )
        assertEquals(
            true,
            parseMailerAutoconfirm("""{"mailer_autoconfirm":true}"""),
        )
        // 字段缺失/类型不对/响应看不懂 -> null，预检不拦截正常注册
        assertNull(parseMailerAutoconfirm("""{"disable_signup":false}"""))
        assertNull(
            parseMailerAutoconfirm("""{"mailer_autoconfirm":"false"}"""),
        )
        assertNull(parseMailerAutoconfirm("not json"))
        assertNull(parseMailerAutoconfirm(""))
    }
}
