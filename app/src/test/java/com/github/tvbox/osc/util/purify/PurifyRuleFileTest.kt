package com.github.tvbox.osc.util.purify

import com.github.tvbox.osc.player.api.PlayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** 规则文件格式：JSON / 裸数组 / 纯文本、限额与异常分支（纯逻辑，不触达配置存储）。 */
class PurifyRuleFileTest {

    @Test
    fun parseJsonObjectItems() {
        val text = """{"schema":1,"category":"purify","items":["a.example.com","path:/x/a.ts"]}"""
        val result = PurifyRuleFile.parse(text)

        assertTrue(result.json)
        assertEquals(listOf("a.example.com", "path:/x/a.ts"), result.rules)
        assertEquals(0, result.duplicate)
        assertEquals(0, result.invalid)
    }

    @Test
    fun parseBareArray() {
        val result = PurifyRuleFile.parse("""["a.example.com","extinf:广告"]""")

        assertTrue(result.json)
        assertEquals(listOf("a.example.com", "extinf:广告"), result.rules)
    }

    @Test
    fun parsePlainTextWithCommentsAndCrlf() {
        val text = "// 规则备份\r\nfqm3u8.cc\r\n\r\n#EXTINF:广告\r\n// 尾注释"
        val result = PurifyRuleFile.parse(text)

        assertFalse(result.json)
        // #EXTINF 是规则本身，不能被 // 之外的注释规则误杀
        assertEquals(listOf("fqm3u8.cc", "#EXTINF:广告"), result.rules)
    }

    @Test
    fun parseStripsBom() {
        val result = PurifyRuleFile.parse("\uFEFF{\"items\":[\"a.example.com\"]}")

        assertTrue(result.json)
        assertEquals(listOf("a.example.com"), result.rules)
    }

    @Test
    fun parseRejectsForeignCategory() {
        try {
            PurifyRuleFile.parse("""{"schema":1,"category":"subscriptions","items":[]}""")
            fail("应拒绝非过滤片段文件")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("过滤片段"))
        }
    }

    @Test
    fun parseRejectsNewerSchema() {
        try {
            PurifyRuleFile.parse("""{"schema":2,"category":"purify","items":[]}""")
            fail("应拒绝更高版本的文件")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("版本"))
        }
    }

    @Test
    fun parseDropsOverlongRulesInsteadOfTruncating() {
        val longRule = "a".repeat(PlayConfig.getVideoPurifyMaxRuleLength()) + ".example.com"
        val result = PurifyRuleFile.parse("""{"items":["$longRule","ok.example.com"]}""")

        assertEquals(listOf("ok.example.com"), result.rules)
        assertEquals(1, result.tooLong)
    }

    @Test
    fun parseCountsDuplicateIgnoringCase() {
        val result = PurifyRuleFile.parse("""{"items":["Ads.example.com","ads.example.com","new.example.com"]}""")

        assertEquals(listOf("Ads.example.com", "new.example.com"), result.rules)
        assertEquals(1, result.duplicate)
    }

    @Test
    fun parseRejectsValueWithLineBreak() {
        val result = PurifyRuleFile.parse("""{"items":["bad\nvalue","ok.example.com"]}""")

        assertEquals(listOf("ok.example.com"), result.rules)
        assertEquals(1, result.invalid)
    }

    @Test
    fun parseCountsNonStringElementsAsInvalid() {
        val result = PurifyRuleFile.parse("""{"items":["ok.example.com",1,{"x":1}]}""")

        assertEquals(listOf("ok.example.com"), result.rules)
        assertEquals(2, result.invalid)
    }

    @Test
    fun parseEmptyText() {
        val result = PurifyRuleFile.parse("   ")

        assertTrue(result.rules.isEmpty())
        assertFalse(result.json)
    }

    @Test
    fun exportedJsonReadsBack() {
        val rules = listOf("fqm3u8.cc", "path:/ads/x.ts", "extinf:广告")
        val parsed = PurifyRuleFile.parse(PurifyRuleFile.toJsonText(rules))

        assertEquals(rules, parsed.rules)
        assertTrue(parsed.json)
    }
}
