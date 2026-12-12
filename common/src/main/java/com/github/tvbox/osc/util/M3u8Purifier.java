package com.github.tvbox.osc.util;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * m3u8 清单净化(纯逻辑,无 UI/播放器依赖;下沉到 :common 后**播放与下载共用同一份实现**)。
 *
 * <p>做三件事:
 * <ol>
 *   <li><b>剥 BOM</b>:带 BOM 的清单会被 {@code startsWith("#EXTM3U")} 判否 → 净化静默失效;</li>
 *   <li><b>剔除少数派分片</b>(广告/占位):按 URL 去掉最后 4 位扩展名后的前缀分组,出现次数最多的算正常分片,
 *       其余整组剔除。广告片在源站常被删掉(404),播放器因为不看它们所以一路顺,而下载器若照单全下就会
 *       "播放不缺、下载缺" —— 两条链路必须用同一份清单。</li>
 *   <li><b>把清单内的相对地址补成绝对地址</b>(分片、{@code #EXT-X-KEY}、{@code #EXT-X-MAP}、
 *       {@code #EXT-X-MEDIA} 等所有 {@code URI="..."} 属性):净化后的清单在播放链路由本机回环提供,
 *       相对地址会被当成回环地址;</li>
 * </ol>
 *
 * <p>无法判定时返回 null(前缀分组过多/结构异常/不是 m3u8),由调用方按"不做净化"处理
 * —— 播放与下载的这一步口径必须一致,否则又会出现两边清单不一样。
 */
public final class M3u8Purifier {
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("URI=\"([^\"]*)\"");

    /**
     * 精准片段地址规则前缀。带此前缀的规则只按分片 URL 的 path 匹配(忽略域名与 query/片段),
     * 因此同一个片段即使从不同域名/带不同签名参数请求也能命中;无前缀的规则仍是关键词子串匹配,
     * 保持存量配置与备份兼容。
     */
    public static final String PATH_RULE_PREFIX = "path:";

    /**
     * EXTINF 规则前缀：按分片自己的 {@code #EXTINF:...} 行匹配（含时长与标题文字），
     * 而不是按分片 URL。适用于广告标记只写在 EXTINF 标题里、URL 毫无特征的资源。
     * 除了标准写法 {@code extinf:用户词}，也接受手输的 {@code #EXTINF:用户词} / {@code #EXTINF 用户词}。
     */
    public static final String EXTINF_RULE_PREFIX = "extinf:";

    /**
     * 域名规则前缀：只比分片地址的域名（host），忽略路径与 {@code ?} 后的参数；
     * 规则 {@code domain:ads.com} 命中 {@code ads.com} 与其子域名 {@code x.ads.com}。
     * 适用于广告走独立域名、但路径每次都不一样的情况。
     */
    public static final String DOMAIN_RULE_PREFIX = "domain:";

    /**
     * 正则关键词前缀：关键词这一档的扩展写法，{@code regex:} 开头的规则按**正则**匹配分片路径
     * （不区分大小写、只要路径里有一处匹配就算命中），用于表达关键词/精准地址表达不了的形态，
     * 如按时长命名的广告切片 {@code regex:\d{2}s\.ts$}、{@code regex:/(ad|ads|promo)\d*\.ts$}。
     * 只对 path 跑，不碰域名与 query —— 需要按域名匹配请用 {@link #DOMAIN_RULE_PREFIX}。
     */
    public static final String REGEX_RULE_PREFIX = "regex:";

    /** 规则模式：关键词（分片 URL 子串）。 */
    public static final int RULE_KEYWORD = 0;
    /** 规则模式：精准片段地址（只比较 URL path）。 */
    public static final int RULE_PATH = 1;
    /** 规则模式：EXTINF 行子串（存量规则，界面已并入「分片」一档，不再单独提供）。 */
    public static final int RULE_EXTINF = 2;
    /** 规则模式：域名（只比较 URL host）。 */
    public static final int RULE_DOMAIN = 3;
    /** 规则模式：正则（界面上属「关键词」一档的扩展写法，只对 URL path 匹配）。 */
    public static final int RULE_REGEX = 4;

    private M3u8Purifier() {
    }

    /** 该规则是否为精准片段地址规则(前缀大小写不敏感)。 */
    public static boolean isPathRule(String value) {
        if (value == null) return false;
        String v = value.trim();
        return v.regionMatches(true, 0, PATH_RULE_PREFIX, 0, PATH_RULE_PREFIX.length());
    }

    /** 该规则是否为正则关键词规则(前缀大小写不敏感)。 */
    public static boolean isRegexRule(String value) {
        if (value == null) return false;
        String v = value.trim();
        return v.regionMatches(true, 0, REGEX_RULE_PREFIX, 0, REGEX_RULE_PREFIX.length());
    }

    /**
     * 编译一条 {@code regex:} 规则；前缀缺失或正则语法错误返回 null（调用方按"这条规则无效"跳过，不抛异常）。
     * 匹配不区分大小写：分片地址归一化成小写后再比对，用户写 {@code AD\d} 也能命中 {@code /ads/ad1.ts}。
     */
    public static Pattern compileRegexRule(String value) {
        String body = ruleValue(value);
        if (body.isEmpty()) return null;
        try {
            return Pattern.compile(body, Pattern.CASE_INSENSITIVE);
        } catch (RuntimeException error) {
            return null;
        }
    }

    /** 该规则是否为域名规则(前缀大小写不敏感)。 */
    public static boolean isDomainRule(String value) {
        if (value == null) return false;
        String v = value.trim();
        return v.regionMatches(true, 0, DOMAIN_RULE_PREFIX, 0, DOMAIN_RULE_PREFIX.length());
    }

    /**
     * EXTINF 前缀长度；不是 EXTINF 规则返回 -1。
     * 兼容三种用户输入：{@code extinf:词}、{@code #EXTINF:词}、{@code #EXTINF 词}。
     */
    private static int extinfPrefixLength(String value) {
        if (value == null) return -1;
        String v = value.trim();
        if (v.regionMatches(true, 0, EXTINF_RULE_PREFIX, 0, EXTINF_RULE_PREFIX.length())) {
            return EXTINF_RULE_PREFIX.length();
        }
        String hashForm = "#extinf";
        if (!v.regionMatches(true, 0, hashForm, 0, hashForm.length())) return -1;
        int i = hashForm.length();
        if (i >= v.length() || (v.charAt(i) != ':' && !Character.isWhitespace(v.charAt(i)))) return -1;
        while (i < v.length() && (v.charAt(i) == ':' || Character.isWhitespace(v.charAt(i)))) i++;
        return i;
    }

    /** 该规则是否为 EXTINF 规则(前缀大小写不敏感)。 */
    public static boolean isExtinfRule(String value) {
        return extinfPrefixLength(value) >= 0;
    }

    /** 规则模式，供 UI 编辑时反推单选状态。 */
    public static int ruleMode(String value) {
        if (isPathRule(value)) return RULE_PATH;
        if (isExtinfRule(value)) return RULE_EXTINF;
        if (isDomainRule(value)) return RULE_DOMAIN;
        if (isRegexRule(value)) return RULE_REGEX;
        return RULE_KEYWORD;
    }

    /** 去掉规则前缀,得到展示/编辑用的原文(精准规则为 path 表达式,域名规则为域名,正则规则为正则原文)。 */
    public static String ruleValue(String value) {
        if (value == null) return "";
        String v = value.trim();
        if (isPathRule(v)) return v.substring(PATH_RULE_PREFIX.length()).trim();
        if (isDomainRule(v)) return v.substring(DOMAIN_RULE_PREFIX.length()).trim();
        if (isRegexRule(v)) return v.substring(REGEX_RULE_PREFIX.length()).trim();
        int extinfPrefix = extinfPrefixLength(v);
        return extinfPrefix >= 0 ? v.substring(extinfPrefix).trim() : v;
    }

    /** 把输入值按模式打包成存储值；会先剥掉已有前缀，避免切换模式时前缀叠加。 */
    public static String buildRule(String value, int mode) {
        String v = value == null ? "" : value.trim();
        // 正则原样保留（大小写与转义都有意义）：显式选正则档，或关键词档里手写 regex: 前缀
        if (mode == RULE_REGEX) return REGEX_RULE_PREFIX + ruleValue(v);
        if (mode == RULE_KEYWORD && isRegexRule(v)) return REGEX_RULE_PREFIX + ruleValue(v);
        if (ruleMode(v) != RULE_KEYWORD) v = ruleValue(v);
        switch (mode) {
            case RULE_PATH:
                return PATH_RULE_PREFIX + v;
            case RULE_DOMAIN:
                return DOMAIN_RULE_PREFIX + v;
            case RULE_EXTINF:
                return EXTINF_RULE_PREFIX + v;
            default:
                return v;
        }
    }

    /** 兼容旧调用方：{@code true} 表示精准地址模式，其余为关键词模式。 */
    public static String buildRule(String value, boolean pathMode) {
        return buildRule(value, pathMode ? RULE_PATH : RULE_KEYWORD);
    }

    /** 去掉开头的 BOM(U+FEFF)与前导空白 */
    public static String stripBom(String content) {
        if (content == null) return "";
        String s = (!content.isEmpty() && content.charAt(0) == '\uFEFF') ? content.substring(1) : content;
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i == 0 ? s : s.substring(i);
    }

    /**
     * Strip a BOM without applying ad filtering, then resolve every playlist URI against its origin.
     * The local loopback endpoint cannot safely serve relative URIs because they would resolve locally.
     * Returns null for malformed URIs so callers can fall back to the origin.
     */
    public static String normalizeForLocalPlayback(String playlistUrl, String playlistText) {
        String content = stripBom(playlistText);
        if (!content.startsWith("#EXTM3U")) return null;
        final URI base;
        try {
            base = URI.create(playlistUrl);
            if (!base.isAbsolute()) return null;
        } catch (IllegalArgumentException e) {
            return null;
        }
        String newline = content.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = content.split("\\r?\\n", -1);
        StringBuilder result = new StringBuilder(content.length() + 128);
        try {
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) result.append(newline);
                String line = lines[i];
                if (line.startsWith("#EXT-X-")) {
                    Matcher matcher = URI_ATTRIBUTE.matcher(line);
                    StringBuffer replacement = new StringBuffer();
                    while (matcher.find()) {
                        String absolute = resolvePlaylistUri(base, matcher.group(1));
                        matcher.appendReplacement(replacement, Matcher.quoteReplacement("URI=\"" + absolute + "\""));
                    }
                    matcher.appendTail(replacement);
                    result.append(replacement);
                } else if (!line.trim().isEmpty() && !line.trim().startsWith("#")) {
                    result.append(resolvePlaylistUri(base, line.trim()));
                } else {
                    result.append(line);
                }
            }
        } catch (IllegalArgumentException e) {
            return null;
        }
        return result.toString();
    }

    private static String resolvePlaylistUri(URI base, String value) {
        URI reference = URI.create(value);
        if (!reference.isAbsolute() && reference.getRawAuthority() == null
                && (reference.getRawPath() == null || reference.getRawPath().isEmpty())
                && reference.getRawQuery() != null) {
            // java.net.URI.resolve("?segment=1") drops the base filename; a query-only HLS
            // reference instead targets the same playlist path with a different query.
            String text = base.toString();
            int end = text.length();
            int query = text.indexOf('?');
            int fragment = text.indexOf('#');
            if (query >= 0) end = Math.min(end, query);
            if (fragment >= 0) end = Math.min(end, fragment);
            return text.substring(0, end) + reference;
        }
        return base.resolve(reference).toString();
    }

    /**
     * 自定义过滤:命中用户规则的分片整段删除,连同它自己的 {@code #EXTINF} 等专属标签一起去掉,
     * 避免留下空条目。规则可混用:
     * <ul>
     *   <li>关键词(无前缀)：分片 URL 的子串（界面的「关键词」）；</li>
     *   <li>{@code regex:}：关键词这一档的正则写法，只对分片 URL 的 path 跑正则（界面同属「关键词」）；</li>
     *   <li>{@code domain:}：只比较分片 URL 的 host，含子域名（界面的「域名」）；</li>
     *   <li>{@code path:}：只比较分片 URL 的 path，忽略域名与 query（界面的「分片」）；</li>
     *   <li>{@code extinf:}：比较分片自己的 {@code #EXTINF:...} 行（标题文字）；存量规则继续生效，界面并入「分片」一档。</li>
     * </ul>
     *
     * <p>采取保守策略:清单含字节范围/fMP4 init/多码率/CUE 标记等
     * 会影响分片序号或解密上下文的结构时返回 null,调用方回退原清单 —— 删错一片比不过滤更糟。
     * 片头/中插广告常见的结构仍可改写:{@code METHOD=NONE} 明文段、带显式 IV 的 AES-128、
     * {@code #EXT-X-MEDIA-SEQUENCE:0}、静态点播清单(VOD/ENDLIST)里的 {@code #EXT-X-DISCONTINUITY}。
     * 缺省 IV 的 AES-128 按媒体序号取 IV,删段会解密错位,继续放弃。全部分片都被命中时也返回 null,
     * 避免把清单删空。
     *
     * @param playlistUrl 清单原始地址(用于把相对分片地址补成绝对地址后再匹配)
     * @param fragments   用户自定义片段,可为空(空则不做任何处理)
     * @return 净化后的 m3u8;无需处理或不可安全改写时返回 null
     */
    public static String removeCustomFragments(String playlistUrl, String m3u8content,
                                               Collection<String> fragments) {
        if (playlistUrl == null || fragments == null || fragments.isEmpty()) return null;
        List<String> keywordNeedles = new ArrayList<>();
        List<String> pathNeedles = new ArrayList<>();
        List<String> extinfNeedles = new ArrayList<>();
        List<String> domainNeedles = new ArrayList<>();
        List<Pattern> regexPatterns = new ArrayList<>();
        for (String fragment : fragments) {
            if (fragment == null) continue;
            String raw = fragment.trim();
            if (raw.isEmpty()) continue;
            // 正则保留原始大小写与转义;编译失败(语法错)的规则跳过,不影响其它规则
            if (isRegexRule(raw)) {
                Pattern pattern = compileRegexRule(raw);
                if (pattern != null) regexPatterns.add(pattern);
                continue;
            }
            String value = raw.toLowerCase(Locale.ROOT);
            if (isPathRule(value)) {
                String path = normalizePath(ruleValue(value));
                if (!path.isEmpty()) pathNeedles.add(path);
            } else if (isDomainRule(value)) {
                String domain = normalizeDomain(ruleValue(value));
                if (!domain.isEmpty()) domainNeedles.add(domain);
            } else if (isExtinfRule(value)) {
                String needle = ruleValue(value);
                if (!needle.isEmpty()) extinfNeedles.add(needle);
            } else {
                keywordNeedles.add(value);
            }
        }
        if (keywordNeedles.isEmpty() && pathNeedles.isEmpty() && extinfNeedles.isEmpty()
                && domainNeedles.isEmpty() && regexPatterns.isEmpty()) return null;

        String content = stripBom(m3u8content);
        if (!content.startsWith("#EXTM3U")) return null;
        String lineBreak = content.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = content.split("\\r?\\n", -1);
        int totalSegments = 0;
        boolean hasDiscontinuity = false;
        boolean isStaticVod = false;
        for (String raw : lines) {
            String line = raw.trim();
            if (isUnsafeForCustomRewrite(line)) return null;
            if (line.equals("#EXT-X-DISCONTINUITY")) hasDiscontinuity = true;
            else if (line.equals("#EXT-X-ENDLIST")
                    || (line.startsWith("#EXT-X-PLAYLIST-TYPE:") && line.contains("VOD"))) isStaticVod = true;
            if (!line.isEmpty() && line.charAt(0) != '#') totalSegments++;
        }
        // 分界标记只在静态点播清单里代表片头/中插广告;直播窗口里的不连续点是时段切换,删段会破坏窗口。
        if (hasDiscontinuity && !isStaticVod) return null;
        if (totalSegments < 2) return null;

        String directory = playlistDirectory(playlistUrl);
        boolean[] drop = new boolean[lines.length];
        int tagStart = -1;
        int removed = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            if (line.charAt(0) == '#') {
                if (tagStart < 0) tagStart = i;
                continue;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            String absolute = absoluteUrl(directory, line);
            String lowerAbsolute = absolute.toLowerCase(Locale.ROOT);
            boolean matched = false;
            for (String needle : keywordNeedles) {
                if (lower.contains(needle) || lowerAbsolute.contains(needle)) {
                    matched = true;
                    break;
                }
            }
            if (!matched && !pathNeedles.isEmpty()) {
                String segmentPath = normalizePath(absolute);
                for (String path : pathNeedles) {
                    // path 以 "/" 开头,endsWith 天然按路径段对齐:
                    // /x/seg1.ts 命中规则 /seg1.ts,但不会误伤 /x/seg10.ts 或 /x/seg1.ts.bak
                    if (segmentPath.equals(path) || segmentPath.endsWith(path)) {
                        matched = true;
                        break;
                    }
                }
            }
            // 域名规则只看 host:命中同一域名及其子域名,不碰路径与签名参数。
            if (!matched && !domainNeedles.isEmpty()) {
                String segmentHost = hostOf(absolute);
                if (!segmentHost.isEmpty()) {
                    for (String domain : domainNeedles) {
                        if (segmentHost.equals(domain) || segmentHost.endsWith("." + domain)) {
                            matched = true;
                            break;
                        }
                    }
                }
            }
            // 正则关键词只跑 path(不碰域名与 query,避免签名参数里的随机串误判),有一处匹配即命中。
            if (!matched && !regexPatterns.isEmpty()) {
                String segmentPath = normalizePath(absolute);
                for (Pattern pattern : regexPatterns) {
                    if (pattern.matcher(segmentPath).find()) {
                        matched = true;
                        break;
                    }
                }
            }
            // EXTINF 规则只看当前分片自己的 #EXTINF 行,不碰 URL,也不跨到别的分片。
            if (!matched && !extinfNeedles.isEmpty()) {
                for (int j = tagStart >= 0 ? tagStart : 0; j < i; j++) {
                    String tag = lines[j].trim();
                    if (!tag.regionMatches(true, 0, "#EXTINF:", 0, 8)) continue;
                    String lowerTag = tag.toLowerCase(Locale.ROOT);
                    for (String needle : extinfNeedles) {
                        if (lowerTag.contains(needle)) {
                            matched = true;
                            break;
                        }
                    }
                    if (matched) break;
                }
            }
            if (matched) {
                // tagStart 是上一条分片之后的第一行标签(含该分片的 #EXTINF 等)。
                // 对第一条分片,它可能是文件开头,里面混有 #EXTM3U 等全局标签 —— 全局标签必须保留,
                // 否则净化后的清单不再以 #EXTM3U 开头而被播放器判废。
                int from = tagStart >= 0 ? tagStart : i;
                for (int j = from; j < i; j++) {
                    String tag = lines[j].trim();
                    if (isPlaylistGlobalTag(tag)) continue; // 保留全局标签
                    drop[j] = true;
                }
                drop[i] = true; // 分片行本身
                removed++;
            }
            tagStart = i + 1;
        }
        if (removed == 0 || removed >= totalSegments) return null;

        StringBuilder filtered = new StringBuilder(content.length());
        for (int i = 0; i < lines.length; i++) {
            if (drop[i]) continue;
            if (filtered.length() > 0) filtered.append(lineBreak);
            filtered.append(lines[i]);
        }
        // 本机回环提供净化后的清单,剩余相对地址必须继续指向原始站点。
        return normalizeForLocalPlayback(playlistUrl, filtered.toString());
    }

    /**
     * 归一化精准规则/分片地址为"可比较的片段路径":去掉 scheme、域名、query 与 fragment,
     * 保留以 {@code /} 开头的路径部分,并以 {@code /} 作为结尾边界。
     * <ul>
     *   <li>{@code https://cdn.a/x/seg1.ts?token=7} → {@code /x/seg1.ts}</li>
     *   <li>{@code /x/seg1.ts} → {@code /x/seg1.ts}</li>
     *   <li>{@code seg1.ts} → {@code /seg1.ts}</li>
     * </ul>
     * 结果以 {@code /} 开头且不带 query;匹配端用 {@code endsWith} 时前面的 "/" 即路径段边界,
     * 不会让 {@code /seg1} 命中 {@code /seg10}。转换失败(非法 URL)时退化为去 query 后的原串,不抛异常。
     */
    private static String normalizePath(String value) {
        if (value == null) return "";
        String s = value.trim();
        // 去 fragment / query(签名参数每次都变,不能参与匹配)
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int query = s.indexOf('?');
        if (query >= 0) s = s.substring(0, query);
        if (s.isEmpty()) return "";
        // 去 scheme + 域名,只留路径
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            int slash = s.indexOf('/', scheme + 3);
            s = slash >= 0 ? s.substring(slash) : "";
        }
        if (s.isEmpty()) return "";
        if (!s.startsWith("/")) s = "/" + s;
        return s.toLowerCase(Locale.ROOT);
    }

    /**
     * 取地址的 host(小写,去端口与 userinfo);不含协议或解析不出返回空串。
     * 域名规则按它比较,不接受子域名之外的模糊匹配。
     */
    public static String hostOf(String url) {
        if (url == null) return "";
        String s = url.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        int end = s.length();
        int slash = s.indexOf('/');
        if (slash >= 0) end = Math.min(end, slash);
        int query = s.indexOf('?');
        if (query >= 0) end = Math.min(end, query);
        int hash = s.indexOf('#');
        if (hash >= 0) end = Math.min(end, hash);
        String host = s.substring(0, end);
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close > 0) host = host.substring(0, close + 1);
        } else {
            int colon = host.indexOf(':');
            if (colon >= 0) host = host.substring(0, colon);
        }
        return host.toLowerCase(Locale.ROOT);
    }

    /**
     * 把用户输入的域名归一化成 host:接受 {@code ads.com}、{@code *.ads.com}、
     * {@code https://ads.com/x?y}，统一输出 {@code ads.com}；空/只有协议时返回空串。
     */
    public static String normalizeDomain(String value) {
        if (value == null) return "";
        String s = value.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("*.")) s = s.substring(2);
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int at = s.lastIndexOf('@');
        if (at >= 0) s = s.substring(at + 1);
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(0, colon);
        return s;
    }

    /**
     * 无前缀的关键词规则是否"看起来是个域名"（形如 {@code ads.example.com}）。
     * 仅用于界面展示分类（标「域名」而非「关键词」），不改变匹配方式 ——
     * 域名本身就是 URL 的子串，关键词匹配天然覆盖。存量规则靠它得到正确标签。
     */
    public static boolean looksLikeDomain(String value) {
        String v = ruleValue(value).toLowerCase(Locale.ROOT);
        if (v.isEmpty() || v.indexOf('/') >= 0 || v.indexOf('?') >= 0
                || v.indexOf(' ') >= 0 || v.indexOf(':') >= 0) return false;
        String[] parts = v.split("\\.");
        if (parts.length < 2) return false;
        for (String part : parts) {
            if (part.isEmpty()) return false;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (!Character.isLetterOrDigit(c) && c != '-') return false;
            }
        }
        String tld = parts[parts.length - 1];
        if (tld.length() < 2) return false;
        for (int i = 0; i < tld.length(); i++) {
            if (!Character.isLetter(tld.charAt(i))) return false;
        }
        return true;
    }

    /** 清单级全局/状态标签:删分片时保留,否则清单会失去头标记/版本信息,或后续分片失去密钥上下文而被判废/黑屏。 */
    private static boolean isPlaylistGlobalTag(String line) {
        return line.equals("#EXTM3U")
                || line.startsWith("#EXT-X-VERSION:")
                || line.startsWith("#EXT-X-TARGETDURATION:")
                || line.equals("#EXT-X-ENDLIST")
                || line.startsWith("#EXT-X-PLAYLIST-TYPE:")
                || line.startsWith("#EXT-X-INDEPENDENT-SEGMENTS")
                || line.equals("#EXT-X-MEDIA-SEQUENCE:0")
                // KEY 是状态声明:从该行起对其后所有分片生效,直到下一个 KEY。
                // 片头广告前声明的 KEY 常被后面的正片复用(同一套 AES 加密),删广告时若把它一起删掉,
                // 正片会失去解密上下文 → 黑屏。多留一个不再有分片跟随的 KEY 声明是无害的
                // (后续 KEY 会覆盖它),而删错 KEY 会毁掉整段正片 —— 按"删错比不过滤更糟"保守保留。
                || line.startsWith("#EXT-X-KEY");
    }

    /**
     * 删除分片会改变序号/解密上下文的结构,统一不做自定义过滤。
     *
     * <p>按片头/中插广告的实际形态放行三类标记(2026-11):{@code METHOD=NONE} 明文段、
     * 显式 IV 的 AES-128、{@code #EXT-X-MEDIA-SEQUENCE:0};{@code #EXT-X-DISCONTINUITY}
     * 放行(静态清单判定在调用处)。缺省 IV 的 AES-128 仍拒绝:它按媒体序号取 IV,
     * 删掉前面的分片会让后续解密错位。{@code #EXT-X-DISCONTINUITY-SEQUENCE} 同理仍拒绝。
     */
    private static boolean isUnsafeForCustomRewrite(String line) {
        if (line.startsWith("#EXT-X-KEY")) return !isRewritableKey(line);
        if (line.startsWith("#EXT-X-MEDIA-SEQUENCE")) return !line.equals("#EXT-X-MEDIA-SEQUENCE:0");
        if (line.equals("#EXT-X-DISCONTINUITY")) return false;
        if (line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")) return true;
        return line.startsWith("#EXT-X-BYTERANGE")
                || line.startsWith("#EXT-X-MAP")
                || line.startsWith("#EXT-X-PROGRAM-DATE-TIME")
                || line.startsWith("#EXT-X-DATERANGE")
                || line.startsWith("#EXT-X-START:")
                || line.startsWith("#EXT-X-STREAM-INF:")
                || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")
                || line.startsWith("#EXT-X-MEDIA:")
                || isCueOut(line) || isCueIn(line) || isCueOutCont(line);
    }

    /** 删段后该 KEY 行仍能正确解密后续分片:{@code METHOD=NONE} 或显式 IV 的 AES-128。 */
    private static boolean isRewritableKey(String line) {
        String upper = line.toUpperCase(Locale.ROOT);
        if (upper.contains("METHOD=NONE")) return true;
        return upper.contains("METHOD=AES-128") && upper.contains("IV=0X");
    }

    private static String playlistDirectory(String playlistUrl) {
        int end = playlistUrl.length();
        int query = playlistUrl.indexOf('?');
        int fragment = playlistUrl.indexOf('#');
        if (query >= 0) end = Math.min(end, query);
        if (fragment >= 0) end = Math.min(end, fragment);
        int scheme = playlistUrl.indexOf("://");
        int slash = playlistUrl.lastIndexOf('/', end - 1);
        if (scheme >= 0 && slash <= scheme + 2) return playlistUrl.substring(0, end) + "/";
        return slash >= 0 ? playlistUrl.substring(0, slash + 1) : "";
    }

    private static boolean isCueOut(String line) {
        return line.equals("#EXT-X-CUE-OUT") || line.startsWith("#EXT-X-CUE-OUT:");
    }

    private static boolean isCueIn(String line) {
        return line.equals("#EXT-X-CUE-IN") || line.startsWith("#EXT-X-CUE-IN:");
    }

    private static boolean isCueOutCont(String line) {
        return line.equals("#EXT-X-CUE-OUT-CONT") || line.startsWith("#EXT-X-CUE-OUT-CONT:");
    }

    /**
     * 移除 m3u8 中的少数派分片(广告),并把清单内相对地址补成绝对地址。
     *
     * @param tsUrlPre   该 m3u8 所在目录(用于拼接相对路径)
     * @param m3u8content m3u8 文本
     * @return 净化后的 m3u8;无法识别(前缀过多/结构异常/非 m3u8)返回 null
     */
    public static String removeMinorityUrl(String tsUrlPre, String m3u8content) {
        String content = stripBom(m3u8content);
        if (!content.startsWith("#EXTM3U")) return null;
        String linesplit = content.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = content.split(linesplit, -1);

        java.util.HashMap<String, Integer> preUrlMap = new java.util.HashMap<>();
        for (String line : lines) {
            if (line.isEmpty() || line.charAt(0) == '#') continue;
            int ilast = line.lastIndexOf('.');
            if (ilast <= 4) continue;
            String preUrl = line.substring(0, ilast - 4);
            Integer n = preUrlMap.get(preUrl);
            preUrlMap.put(preUrl, n == null ? 1 : n + 1);
        }
        if (preUrlMap.size() <= 1) return null;
        if (preUrlMap.size() > 5) return null; // 前缀种类太多,无法判定哪个是广告

        int maxTimes = 0;
        String maxTimesPreUrl = "";
        for (java.util.Map.Entry<String, Integer> e : preUrlMap.entrySet()) {
            if (e.getValue() > maxTimes) {
                maxTimesPreUrl = e.getKey();
                maxTimes = e.getValue();
            }
        }
        if (maxTimes == 0) return null;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            // 所有带 URI="..." 的标签都要补绝对地址(#EXT-X-KEY 的多密钥轮换、#EXT-X-MAP 的 fMP4 init 段、
            // #EXT-X-MEDIA / #EXT-X-I-FRAME-STREAM-INF 等)
            if (line.startsWith("#EXT-X-") && line.contains("URI=\"")) {
                String uri = substringBetween(line, "URI=\"", "\"");
                if (uri != null) {
                    String absUri = absoluteUrl(tsUrlPre, uri);
                    if (!absUri.equals(uri)) {
                        lines[i] = line.replace("URI=\"" + uri + "\"", "URI=\"" + absUri + "\"");
                    }
                }
            }
            if (lines[i].isEmpty() || lines[i].charAt(0) == '#') continue;
            if (lines[i].startsWith(maxTimesPreUrl)) {
                lines[i] = absoluteUrl(tsUrlPre, lines[i]);
            } else {
                if (i > 0 && !lines[i - 1].isEmpty() && lines[i - 1].charAt(0) == '#') {
                    lines[i - 1] = ""; // 连同它的 #EXTINF 一起清掉,避免留下"空时长"条目
                }
                lines[i] = "";
            }
        }
        StringBuilder sb = new StringBuilder(content.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append(linesplit);
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    /**
     * 把 m3u8 里的相对地址补成绝对地址(纯字符串处理,便于单测)。
     *
     * @param tsUrlPre m3u8 所在目录(如 {@code https://cdn/a/b/})
     * @param url      待补的地址:已是绝对地址原样返回;以 {@code /} 开头按站点根拼;其余按目录拼
     */
    public static String absoluteUrl(String tsUrlPre, String url) {
        if (url == null || url.isEmpty()) return url;
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        String pre = tsUrlPre == null ? "" : tsUrlPre;
        if (url.startsWith("/")) {
            // 取站点根(scheme://host[:port]):跳过 https:// 的两个斜杠后再找第一个斜杠。
            // 找不到(如 base 就是 https://host,没有路径)时退化为去掉结尾斜杠 —— 原来直接
            // substring(0, -1) 会抛 StringIndexOutOfBoundsException,整条播放链路异常
            int idx = pre.indexOf('/', 9);
            String origin = idx > 0 ? pre.substring(0, idx) : trimEndSlash(pre);
            return origin + url;
        }
        String dir = pre.endsWith("/") ? pre : pre + "/";
        return dir + url;
    }

    /** 取 {@code open} 与 {@code close} 之间的第一段(取不到返回 null) */
    private static String substringBetween(String text, String open, String close) {
        int a = text.indexOf(open);
        if (a < 0) return null;
        int start = a + open.length();
        int b = text.indexOf(close, start);
        if (b < 0) return null;
        return text.substring(start, b);
    }

    private static String trimEndSlash(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '/') end--;
        return s.substring(0, end);
    }
}
