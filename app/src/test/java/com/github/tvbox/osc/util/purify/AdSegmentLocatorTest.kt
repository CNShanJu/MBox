package com.github.tvbox.osc.util.purify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放中「标记广告」的纯逻辑：按进度定位分片、从分片地址/标题解析候选规则，且只给不波及正片的候选。
 * 本机代理（`127.0.0.1/proxy?...`）的清单要先还原源站地址再解析。
 */
class AdSegmentLocatorTest {

    private fun playlist(vararg lines: String): String = "#EXTM3U\n" + lines.joinToString("\n")

    /** 正片 count 片在 /video/xunqinji，广告 adCount 片在另一目录；返回 (清单, 广告分片地址) */
    private fun adInOtherDir(mainCount: Int, adCount: Int, adDir: String): Pair<String, String> {
        val main = (0 until mainCount).flatMap { listOf("#EXTINF:6.0,", "https://a.com/video/xunqinji/seg-$it.ts") }
        val ad = (0 until adCount).flatMap { n -> listOf("#EXTINF:5.0,", "https://a.com$adDir/seg-$n.ts") }
        val mid = mainCount / 2 * 2
        return Pair(playlist(*(main.take(mid) + ad + main.drop(mid)).toTypedArray()), "https://a.com$adDir/seg-0.ts")
    }

    @Test
    fun imageSequenceAdsAreCoveredByOneExtensionRule() {
        // 片头 logo 用图片轮播：每帧一个独立地址(hash+时间戳都不同)，只有 .png 是共同特征
        val png = (0 until 6).flatMap { n ->
            listOf("#EXTINF:5.0,", "https://ad.cdn.com/file/hash$n/17881849$n.png")
        }
        val main = (0 until 60).flatMap { listOf("#EXTINF:6.0,", "https://ad.cdn.com/video/seg-$it.ts") }
        val content = playlist(*(png + main).toTypedArray())
        val segment = AdSegmentLocator.segmentAt(content, 0)!!

        val candidates = AdSegmentLocator.candidates(content, segment)
        val keyword = candidates.first { it.kind == AdRuleKind.KEYWORD }
        // 一条 .png 覆盖整组图片广告，而不是只删当前这一帧
        assertEquals(".png", keyword.value)
        assertEquals(6, keyword.hits)
    }

    @Test
    fun imageAdsAreStillOfferedEvenWhenTheyTakeHalfThePlaylist() {
        // 图片广告可以占到一半以上(正片是 ts,图片不可能是正片),只要不覆盖整条清单就给
        val png = (0 until 30).flatMap { n ->
            listOf("#EXTINF:5.0,", "https://ad.cdn.com/file/h$n/17881849$n.png")
        }
        val main = (0 until 30).flatMap { listOf("#EXTINF:6.0,", "https://ad.cdn.com/video/seg-$it.ts") }
        val content = playlist(*(png + main).toTypedArray())
        val segment = AdSegmentLocator.segmentAt(content, 0)!!

        val keyword = AdSegmentLocator.candidates(content, segment).first { it.kind == AdRuleKind.KEYWORD }
        assertEquals(".png", keyword.value)
        assertEquals(30, keyword.hits)
    }

    @Test
    fun extensionRuleIsNotOfferedWhenEverythingSharesIt() {
        // 整条都是 png(图片流)时扩展名没有区分度,不再提供
        val all = (0 until 20).flatMap { listOf("#EXTINF:6.0,", "https://a.com/img/f$it.png") }
        val content = playlist(*all.toTypedArray())
        val segment = AdSegmentLocator.segmentAt(content, 0)!!
        assertTrue(AdSegmentLocator.candidates(content, segment).none { it.kind == AdRuleKind.KEYWORD })
    }

    @Test
    fun segmentAtFollowsCumulativeDurations() {
        val content = playlist(
            "#EXTINF:10.0,", "https://a.com/0.ts",
            "#EXTINF:20.5,", "https://a.com/1.ts",
            "#EXTINF:30.0,", "https://a.com/2.ts",
        )
        assertEquals("https://a.com/0.ts", AdSegmentLocator.segmentAt(content, 0)!!.url)
        assertEquals("https://a.com/1.ts", AdSegmentLocator.segmentAt(content, 10_000)!!.url)
        assertEquals("https://a.com/1.ts", AdSegmentLocator.segmentAt(content, 30_499)!!.url)
        assertEquals("https://a.com/2.ts", AdSegmentLocator.segmentAt(content, 30_500)!!.url)
        // 超出总时长取最后一片
        assertEquals("https://a.com/2.ts", AdSegmentLocator.segmentAt(content, 999_999)!!.url)
        assertNull(AdSegmentLocator.segmentAt(null, 0))
    }

    @Test
    fun segmentReadsExtinfTitleAndIndex() {
        val content = playlist("#EXTINF:5,广告", "https://a.com/ad-0.ts", "#EXTINF:6,", "https://a.com/seg-1.ts")
        val all = AdSegmentLocator.segments(content)
        assertEquals(2, all.size)
        assertEquals("广告", all[0].title)
        assertEquals(5.0, all[0].durationSec, 0.0)
        assertEquals(1, all[1].index)
        assertEquals("", all[1].title)
    }

    @Test
    fun adInItsOwnDirectoryOffersExactPathAndTheDirectoryKeyword() {
        val (content, adUrl) = adInOtherDir(mainCount = 240, adCount = 12, adDir = "/20261119/eklz2yh9/1000kb/hls")
        val segment = AdSegmentLocator.segmentAt(content, 240 / 2 * 6_000L)!!
        assertEquals(adUrl, segment.url)

        val candidates = AdSegmentLocator.candidates(content, segment)
        // 分片:只命中这一片
        assertEquals(AdRuleKind.PATH, candidates[0].kind)
        assertEquals("/20261119/eklz2yh9/1000kb/hls/seg-0.ts", candidates[0].value)
        assertEquals("path:/20261119/eklz2yh9/1000kb/hls/seg-0.ts", candidates[0].rule)
        assertEquals(1, candidates[0].hits)
        // 关键词:同主机与文件名前缀正片也在用,不提供;目录名里挑含字母且最长的那个,命中恰好是全部广告
        assertEquals(AdRuleKind.KEYWORD, candidates[1].kind)
        assertEquals("/eklz2yh9/", candidates[1].value)
        assertEquals("/eklz2yh9/", candidates[1].rule)
        assertEquals(12, candidates[1].hits)
        // 域名:整份清单同一个域名,没有区分度,不提供
        assertEquals(2, candidates.size)
    }

    @Test
    fun sameDirectoryAdsAreToldApartByFileNamePrefix() {
        val main = (0 until 27).flatMap { listOf("#EXTINF:6.0,", "https://a.com/hls/seg-$it.ts") }
        val ad = (0 until 3).flatMap { listOf("#EXTINF:5.0,", "https://a.com/hls/ad-$it.ts") }
        val content = playlist(*(ad + main).toTypedArray())
        val segment = AdSegmentLocator.segmentAt(content, 1_000)!!

        val keyword = AdSegmentLocator.candidates(content, segment).first { it.kind == AdRuleKind.KEYWORD }
        assertEquals("ad-", keyword.value)
        assertEquals(3, keyword.hits)
    }

    @Test
    fun adsOnTheirOwnHostOfferBothHostAndDomainRule() {
        val main = (0 until 30).flatMap { listOf("#EXTINF:6.0,", "https://v.cdn.com/video/xunqinji/seg-$it.ts") }
        val ad = (0 until 3).flatMap { n -> listOf("#EXTINF:5.0,", "https://ad.cdn.com/video/adjump/time/$n.ts") }
        val content = playlist(*(ad + main).toTypedArray())
        val segment = AdSegmentLocator.segmentAt(content, 2_000)!!

        val candidates = AdSegmentLocator.candidates(content, segment)
        val keyword = candidates.first { it.kind == AdRuleKind.KEYWORD }
        assertEquals("ad.cdn.com", keyword.value)
        assertEquals(3, keyword.hits)
        // 域名档与关键词档口径不同（一个只比 host、一个比地址子串），但同一个源都能用
        val domain = candidates.first { it.kind == AdRuleKind.DOMAIN }
        assertEquals("ad.cdn.com", domain.value)
        assertEquals("domain:ad.cdn.com", domain.rule)
        assertEquals(3, domain.hits)
    }

    @Test
    fun keywordReachingHalfThePlaylistIsNotOffered() {
        // 3 片里只有 1 片在别处才算特征;2 片共用同一个目录就不是
        val (content, adUrl) = adInOtherDir(mainCount = 2, adCount = 1, adDir = "/ads")
        val segment = AdSegmentLocator.segmentAt(content, 6_000)!!
        assertEquals(adUrl, segment.url)
        assertTrue(AdSegmentLocator.candidates(content, segment).any { it.kind == AdRuleKind.KEYWORD })

        val shared = playlist(
            "#EXTINF:6.0,", "https://a.com/ads/a.ts",
            "#EXTINF:6.0,", "https://a.com/ads/b.ts",
            "#EXTINF:6.0,", "https://a.com/video/c.ts",
        )
        val kinds = AdSegmentLocator.candidates(shared, AdSegmentLocator.segmentAt(shared, 0)!!).map { it.kind }
        assertEquals(listOf(AdRuleKind.PATH), kinds)
    }

    @Test
    fun titleIsNoLongerAnIndependentCandidateKind() {
        // 「分片标题」已并入「分片」一档，解析只给 关键词 / 域名 / 分片 三种
        val titled = (0 until 3).flatMap { listOf("#EXTINF:5,广告", "https://a.com/hls/t-$it.ts") }
        val main = (0 until 17).flatMap { listOf("#EXTINF:6.0,", "https://a.com/hls/seg-$it.ts") }
        val content = playlist(*(titled + main).toTypedArray())
        val segment = AdSegmentLocator.segmentAt(content, 1_000)!!

        val candidates = AdSegmentLocator.candidates(content, segment)
        assertTrue(candidates.none { it.rule.startsWith("extinf:") })
        assertEquals(listOf(AdRuleKind.PATH, AdRuleKind.KEYWORD), candidates.map { it.kind })
        assertEquals("t-", candidates.first { it.kind == AdRuleKind.KEYWORD }.value)
    }

    @Test
    fun pathCandidateDropsHostQueryAndFragment() {
        val content = playlist(
            "#EXTINF:6.0,", "https://a.com/x/y.ts?sign=1#f",
            "#EXTINF:6.0,", "https://a.com/x/z.ts",
        )
        val candidate = AdSegmentLocator.candidates(content, AdSegmentLocator.segmentAt(content, 0)!!).first()
        assertEquals("/x/y.ts", candidate.value)
        assertEquals("path:/x/y.ts", candidate.rule)
    }

    @Test
    fun pathCandidateIsNotOfferedWhenItWouldEmptyThePlaylist() {
        // 单片清单:删掉唯一一片等于删空,过滤会被放弃,规则没有意义 → 不给
        val content = playlist("#EXTINF:6.0,", "https://a.com/x/y.ts?sign=1#f")
        assertTrue(AdSegmentLocator.candidates(content, AdSegmentLocator.segmentAt(content, 0)!!).isEmpty())
    }

    @Test
    fun overlongPathFallsBackToItsTail() {
        // 路径超过 128 字时不能整条丢掉：path 规则按 endsWith 匹配，从 / 开始的尾部一样只命中这一片
        val longDir = "/" + "d".repeat(200) + "/x"
        val content = playlist(
            "#EXTINF:6.0,", "https://a.com$longDir/seg-0.ts",
            "#EXTINF:6.0,", "https://a.com/keep-1.ts",
            "#EXTINF:6.0,", "https://a.com/keep-2.ts",
        )
        val path = AdSegmentLocator.candidates(content, AdSegmentLocator.segmentAt(content, 0)!!)
            .firstOrNull { it.kind == AdRuleKind.PATH }
        assertEquals("/x/seg-0.ts", path?.value)
        assertEquals(1, path?.hits)
    }

    // ------------------------------------------------------------------
    // 本机代理清单：第三方源把分片写成 127.0.0.1/proxy?... 时不能拿 /proxy 当规则
    // ------------------------------------------------------------------

    @Test
    fun proxySegmentRestoresRealUrlBeforeParsing() {
        val real = "https://ad.cdn.a.com/ads/seg-0.ts"
        // 广告在独立域名,正片在另一个域名:还原后两者都能解析出有区分度的规则
        val ad = (0 until 3).flatMap { n ->
            listOf("#EXTINF:5.0,", "http://127.0.0.1:9978/proxy?do=play&id=ad$n&url=" +
                java.net.URLEncoder.encode("https://ad.cdn.a.com/ads/seg-$n.ts", "UTF-8"))
        }
        val main = (0 until 30).flatMap { listOf("#EXTINF:6.0,", "https://v.cdn.a.com/main/seg-$it.ts") }
        val content = playlist(*(ad + main).toTypedArray())

        val segment = AdSegmentLocator.segmentAt(content, 0)!!
        assertEquals(real, segment.realUrl)
        assertEquals(real, segment.displayUrl)

        val candidates = AdSegmentLocator.candidates(content, segment)
        // 路径规则来自还原后的源站地址,不是 /proxy
        val path = candidates.first { it.kind == AdRuleKind.PATH }
        assertEquals("/ads/seg-0.ts", path.value)
        assertTrue(candidates.none { it.value == "/proxy" })
        // 域名同样来自源站地址
        assertEquals("ad.cdn.a.com", candidates.first { it.kind == AdRuleKind.DOMAIN }.value)
    }

    @Test
    fun proxySegmentWithoutRealUrlFallsBackToQueryFeature() {
        // 代理参数里没有源站地址：只剩 query 里的分片 id 有区分度
        val ad = (0 until 2).flatMap { n ->
            listOf("#EXTINF:5.0,", "http://127.0.0.1:9978/proxy?do=seg&uri=adseg$n")
        }
        val main = (0 until 20).flatMap { listOf("#EXTINF:6.0,", "http://127.0.0.1:9978/proxy?do=seg&uri=main$it") }
        val content = playlist(*(ad + main).toTypedArray())

        val segment = AdSegmentLocator.segmentAt(content, 0)!!
        assertNull(segment.realUrl)

        val candidates = AdSegmentLocator.candidates(content, segment)
        // /proxy 命中全部片,不能当路径规则
        assertTrue(candidates.none { it.kind == AdRuleKind.PATH })
        assertTrue(candidates.none { it.kind == AdRuleKind.DOMAIN })
        val keyword = candidates.first { it.kind == AdRuleKind.KEYWORD }
        assertEquals("adseg0", keyword.value)
        assertEquals(1, keyword.hits)
    }
}
