package com.github.tvbox.osc.util.purify

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 线上规则地址的校验口径：只放行 http/https，本机路径要走「本地文件」那条路。 */
class PurifyRuleSourceTest {

    @Test
    fun acceptsHttpAndHttps() {
        assertNull(PurifyRuleSource.urlError("https://example.com/rules.txt"))
        assertNull(PurifyRuleSource.urlError("http://example.com/rules.json"))
        // 协议大小写不敏感
        assertNull(PurifyRuleSource.urlError("HTTPS://Example.com/rules.txt"))
        // 首尾空白先 trim 再判断
        assertNull(PurifyRuleSource.urlError("  https://example.com/rules.txt  "))
    }

    @Test
    fun rejectsEmptyOrBlank() {
        assertNotNull(PurifyRuleSource.urlError(null))
        assertNotNull(PurifyRuleSource.urlError(""))
        assertNotNull(PurifyRuleSource.urlError("   "))
    }

    @Test
    fun rejectsNonHttpSchemes() {
        assertNotNull(PurifyRuleSource.urlError("file:///sdcard/rules.txt"))
        assertNotNull(PurifyRuleSource.urlError("content://media/rules.txt"))
        // 没写协议的裸地址也不接受：否则会当成相对路径请求本机服务
        assertNotNull(PurifyRuleSource.urlError("example.com/rules.txt"))
    }

    @Test
    fun rejectsWhitespaceAndOverlong() {
        assertNotNull(PurifyRuleSource.urlError("https://example.com/a b.txt"))
        assertNotNull(PurifyRuleSource.urlError("https://a.com/" + "x".repeat(PurifyRuleSource.MAX_URL_LENGTH)))
    }
}
