package com.github.tvbox.osc.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 规则合并与出厂片段 seed：纯函数边界（不触达 PrefsDataStore，内置规则直接取文件）。 */
class PurifyConfigMergeTest {

    private val builtIn: List<String> =
        PurifyConfig.parseDefaultFragments(File(ASSET_PATH).readText()).values.flatten()

    @Test
    fun seedMergeKeepsUserRulesFirstAndWithinReadLimit() {
        val userRules = (1..PurifyConfig.MAX_FRAGMENT_COUNT).map { "user-$it.example.com" }
        val merged = PurifyConfig.seedMerge(userRules, builtIn)

        assertEquals(PurifyConfig.MAX_FRAGMENT_COUNT, merged.size)
        // 用户条目必须全部保留，默认片段在满额时一条都进不来。
        assertEquals(userRules, merged)
        assertFalse(merged.any { it in builtIn })
    }

    @Test
    fun seedMergeAppendsDefaultsWhenThereIsRoom() {
        val existing = listOf("mine.example.com")
        val merged = PurifyConfig.seedMerge(existing, builtIn)

        assertEquals(existing.first(), merged.first())
        assertEquals(1 + builtIn.size, merged.size)
        assertTrue(merged.containsAll(builtIn))
    }

    @Test
    fun mergeDeduplicatesIgnoringCaseAndKeepsOrder() {
        val outcome = PurifyConfig.merge(
            listOf("ads.example.com", "path:/x/ad.ts"),
            listOf("ADS.example.com", "new.example.com", "path:/X/ad.ts", "extinf:广告")
        )

        assertEquals(2, outcome.added)
        assertEquals(2, outcome.duplicated)
        assertEquals(0, outcome.overflow)
        assertEquals(
            listOf("ads.example.com", "path:/x/ad.ts", "new.example.com", "extinf:广告"),
            outcome.merged
        )
    }

    @Test
    fun mergeCountsOverflowWhenFull() {
        val existing = (1..PurifyConfig.MAX_FRAGMENT_COUNT).map { "rule-$it.example.com" }
        val outcome = PurifyConfig.merge(existing, listOf("extra-1.example.com", "extra-2.example.com"))

        assertEquals(0, outcome.added)
        assertEquals(2, outcome.overflow)
        assertEquals(PurifyConfig.MAX_FRAGMENT_COUNT, outcome.merged.size)
    }

    @Test
    fun mergeSkipsOverlongRuleInsteadOfTruncating() {
        val longRule = "a".repeat(PurifyConfig.MAX_FRAGMENT_LENGTH) + ".example.com"
        val outcome = PurifyConfig.merge(emptyList(), listOf(longRule, "ok.example.com"))

        assertEquals(1, outcome.added)
        assertEquals(listOf("ok.example.com"), outcome.merged)
        assertFalse(outcome.merged.any { it.length > PurifyConfig.MAX_FRAGMENT_LENGTH })
    }

    @Test
    fun normalizeSkipsOverlongRuleInsteadOfTruncating() {
        // 存储值含前缀(path: / extinf:)后超长:必须整条丢弃,不能截断成另一条路径
        val overlong = "path:/" + "a".repeat(PurifyConfig.MAX_FRAGMENT_LENGTH)
        assertEquals(listOf("ok.example.com"), PurifyConfig.normalize(listOf(overlong, "ok.example.com")))
    }

    @Test
    fun normalizeDropsEntriesBeyondLimit() {
        val rules = (1..PurifyConfig.MAX_FRAGMENT_COUNT + 2).map { "rule-$it.example.com" }
        assertEquals(PurifyConfig.MAX_FRAGMENT_COUNT, PurifyConfig.normalize(rules).size)
    }

    @Test
    fun mergeTreatsBlankEntriesAsNoise() {
        val outcome = PurifyConfig.merge(emptyList(), listOf("", "   ", "\t", "ok.example.com"))

        assertEquals(1, outcome.added)
        assertEquals(0, outcome.duplicated)
        assertEquals(listOf("ok.example.com"), outcome.merged)
    }

    private companion object {
        const val ASSET_PATH = "src/main/assets/purify/defaults.txt"
    }
}
