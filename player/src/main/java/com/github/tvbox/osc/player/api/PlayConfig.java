package com.github.tvbox.osc.player.api;

import com.github.tvbox.osc.config.PrefsDataStore;
import com.github.tvbox.osc.config.PurifyConfig;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 播放配置门面（配置门面模式 3.6：数据自持 + 模块内持久化 + 变更订阅）。
 * <p>
 * 数据维护在播放模块内部（Hawk 键沿用旧应用 key，与历史设置兼容，独立模块不依赖 app 的 HawkConfig）；
 * 对外只暴露 查询 / 操作 / 订阅 / 备份：
 * <ul>
 *   <li>查询：getPlayType / getRenderType / getScaleType / getTimeStep / isPlayCacheEnabled /
 *       getBackgroundPlayType / getVideoPurifyMode / getVideoSpeed / 字幕三件套</li>
 *   <li>操作：对应 setXxx（内部校验 + 持久化 + 广播变更）</li>
 *   <li>订阅：{@link #subscribe(Listener)}——设置页等关注方刷新 UI</li>
 *   <li>备份：{@link #exportConfig()} / {@link #importConfig(Map)}（BackupDialog 聚合）</li>
 * </ul>
 * 展示名转换（getScaleName/getPlayerName/getRenderName）属 UI 层，留在 app 的 PlayerHelper。
 */
public final class PlayConfig {

    // 键沿用旧应用 key（兼容历史设置）
    private static final String KEY_PLAY_TYPE = "play_type";          // 0 系统 2 Media3 10 MX...
    private static final String KEY_PLAY_RENDER = "play_render";      // 0 texture 1 surface
    private static final String KEY_PLAY_SCALE = "play_scale";
    private static final String KEY_PLAY_TIME_STEP = "play_time_step";
    private static final String KEY_IJK_CACHE_PLAY = PlayCacheMigration.LEGACY_KEY;
    // 播放缓存/预载(二级设置页)。master 关时播放器走各自默认缓冲,不放大。
    private static final String KEY_PLAY_CACHE_ENABLED = PlayCacheMigration.ENABLED_KEY;
    private static final String KEY_PRELOAD_NEXT = "preload_next_episode";
    private static final String KEY_PRELOAD_DURATION = "preload_duration_s";
    private static final String KEY_CACHE_WHILE_PLAY = PlayCacheMigration.WHILE_PLAY_KEY;
    private static final String KEY_PLAY_CACHE_CAPACITY = "play_cache_capacity_mb";
    private static final String KEY_BACKGROUND_PLAY_TYPE = "background_play_type";
    private static final String KEY_VIDEO_PURIFY = "video_purify";
    private static final String KEY_VIDEO_PURIFY_MODE = PurifyConfig.KEY_VIDEO_PURIFY_MODE;
    private static final String KEY_VIDEO_SPEED = "video_speed";
    private static final String KEY_SUBTITLE_OPEN = "subtitle_open";
    private static final String KEY_SUBTITLE_TEXT_SIZE = "subtitle_text_size";
    private static final String KEY_SUBTITLE_TIME_DELAY = "subtitle_time_delay";

    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();

    public static final int VIDEO_PURIFY_OFF = 0;
    public static final int VIDEO_PURIFY_FILTER = 1;
    /** 原「增强过滤」档已改为「自定义过滤」，值 2 不变以兼容存量配置与备份。 */
    public static final int VIDEO_PURIFY_CUSTOM = PurifyConfig.VIDEO_PURIFY_CUSTOM;
    /** @deprecated 历史常量名，新代码请用 {@link #VIDEO_PURIFY_CUSTOM}。 */
    @Deprecated
    public static final int VIDEO_PURIFY_ENHANCED = VIDEO_PURIFY_CUSTOM;
    public static final float DEFAULT_VIDEO_SPEED = 3.0f;
    private static final List<Float> VIDEO_SPEED_OPTIONS = Collections.unmodifiableList(
            Arrays.asList(2.0f, 3.0f, 4.0f, 5.0f));

    private PlayConfig() {
    }

    public interface Listener {
        void onConfigChanged();
    }



    // ── 查询 ──

    /** 默认播放器：0 系统 2 Media3 10 MX...，默认 0；原 1=IJK 已移除，存量值回落到 2 */
    public static int getPlayType() {
        int t = PrefsDataStore.getInt(KEY_PLAY_TYPE, 0);
        return t == 1 ? 2 : t;
    }

    /** 渲染方式：0 texture 1 surface，默认 1；已保存的用户选择保持不变 */
    public static int getRenderType() {
        return PrefsDataStore.getInt(KEY_PLAY_RENDER, 1);
    }

    /** 画面缩放（0-5），默认 0 */
    public static int getScaleType() {
        return PrefsDataStore.getInt(KEY_PLAY_SCALE, 0);
    }

    /** 长按倍速步进（秒），默认 1 */
    public static int getTimeStep() {
        return PrefsDataStore.getInt(KEY_PLAY_TIME_STEP, 1);
    }

    // ── 播放缓存/预载 ──

    public static final int PRELOAD_DURATION_MIN_S = 10;
    public static final int PRELOAD_DURATION_MAX_S = 300;
    public static final int PRELOAD_DURATION_DEFAULT_S = 60;
    public static final int CACHE_CAPACITY_MIN_MB = 256;
    public static final int CACHE_CAPACITY_MAX_MB = 8192;
    public static final int CACHE_CAPACITY_DEFAULT_MB = 1024;

    /** 播放缓存总闸恒开(设置页已移除独立总开关)：缓存功能始终可用，各子项(边播边缓存/预载)独立控制。 */
    public static boolean isPlayCacheEnabled() {
        return true;
    }

    /** 下一集预载（仅 Exo 内核 + 直链源），默认关 */
    public static boolean isPreloadNextEnabled() {
        return PrefsDataStore.getBoolean(KEY_PRELOAD_NEXT, false);
    }

    /** 下一集预载时长（秒）：预载下一集从片头后起这么多秒，默认 60 */
    public static int getPreloadDurationS() {
        int v = PrefsDataStore.getInt(KEY_PRELOAD_DURATION, PRELOAD_DURATION_DEFAULT_S);
        return clamp(v, PRELOAD_DURATION_MIN_S, PRELOAD_DURATION_MAX_S);
    }

    /** 边播边缓存(磁盘缓存,Media3 通用)，新装默认开；与总开关共用归一策略。 */
    public static boolean isCacheWhilePlay() {
        return readCacheSnapshot().getWhilePlay();
    }

    private static Boolean readOptionalBoolean(String key, boolean fallback) {
        return PrefsDataStore.contains(key) ? PrefsDataStore.getBoolean(key, fallback) : null;
    }

    /** PrefsDataStore 的 get/contains 均为内存读取；新键齐备后不再读取旧值。 */
    private static PlayCacheMigration.Snapshot readCacheSnapshot() {
        Boolean enabled = readOptionalBoolean(KEY_PLAY_CACHE_ENABLED, true);
        Boolean whilePlay = readOptionalBoolean(KEY_CACHE_WHILE_PLAY, true);
        Boolean legacy = enabled == null || whilePlay == null
                ? readOptionalBoolean(KEY_IJK_CACHE_PLAY, false) : null;
        return PlayCacheMigration.resolve(enabled, whilePlay, legacy);
    }

    /**
     * 在 PrefsDataStore.init 完成后的共享后台初始化边界调用；getter 不调用此方法。
     * 幂等：先确认两个新键落盘，再清理旧键。返回 false 表示写入/清理未完成，可重试。
     * 已处于存储回滚作用域时，持久化异常继续向外传播，不创建嵌套作用域。
     */
    public static boolean migrateLegacyCacheConfig() {
        return persistCacheSnapshot(readCacheSnapshot()) && !PrefsDataStore.contains(KEY_IJK_CACHE_PLAY);
    }

    private static boolean persistCacheSnapshot(PlayCacheMigration.Snapshot snapshot) {
        if (!PrefsDataStore.contains(KEY_PLAY_CACHE_ENABLED)
                || !PrefsDataStore.contains(KEY_CACHE_WHILE_PLAY)
                || PrefsDataStore.getBoolean(KEY_PLAY_CACHE_ENABLED, false) != snapshot.getEnabled()
                || PrefsDataStore.getBoolean(KEY_CACHE_WHILE_PLAY, true) != snapshot.getWhilePlay()) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put(KEY_PLAY_CACHE_ENABLED, snapshot.getEnabled());
            values.put(KEY_CACHE_WHILE_PLAY, snapshot.getWhilePlay());
            // put 吞 I/O 异常，不能作为迁移完成凭据；importAll 原子落盘并明确返回结果。
            if (PrefsDataStore.importAll(values) != values.size()) return false;
        }
        // 即使删除失败，已落盘的新键仍是权威；保留旧键供下次边界重试清理。
        if (PrefsDataStore.contains(KEY_IJK_CACHE_PLAY)) PrefsDataStore.delete(KEY_IJK_CACHE_PLAY);
        return true;
    }

    private static void writeCacheConfig(Boolean enabled, Boolean whilePlay) {
        PlayCacheMigration.Snapshot before = readCacheSnapshot();
        PlayCacheMigration.Snapshot after = PlayCacheMigration.resolve(
                enabled != null ? enabled : before.getEnabled(),
                whilePlay != null ? whilePlay : before.getWhilePlay(), null);
        // 即使有效值相同也要补齐缺失键，不能因 setter 的等值短路跳过迁移。
        if (persistCacheSnapshot(after) && !after.equals(before)) fireChanged();
    }

    /** 播放磁盘缓存容量（MB），默认 1024(=1GB) */
    public static int getCacheCapacityMb() {
        int v = PrefsDataStore.getInt(KEY_PLAY_CACHE_CAPACITY, CACHE_CAPACITY_DEFAULT_MB);
        return clamp(v, CACHE_CAPACITY_MIN_MB, CACHE_CAPACITY_MAX_MB);
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    /** 避免用 String.join（API 26），保持 minSdk 24 可用。 */
    private static String joinFragments(List<String> fragments) {
        if (fragments == null || fragments.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String fragment : fragments) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(fragment);
        }
        return sb.toString();
    }

    /** 后台播放：0 关闭 1 开启 2 画中画，默认 0 */
    public static int getBackgroundPlayType() {
        int mode = PrefsDataStore.getInt(KEY_BACKGROUND_PLAY_TYPE, 0);
        return mode >= 0 && mode <= 2 ? mode : 0;
    }

    /** 广告过滤模式。旧布尔设置映射到关闭/原有过滤，默认仍是原有过滤。 */
    public static int getVideoPurifyMode() {
        int mode = PrefsDataStore.getInt(KEY_VIDEO_PURIFY_MODE, -1);
        if (mode >= VIDEO_PURIFY_OFF && mode <= VIDEO_PURIFY_CUSTOM) return mode;
        return PrefsDataStore.getBoolean(KEY_VIDEO_PURIFY, true)
                ? VIDEO_PURIFY_FILTER : VIDEO_PURIFY_OFF;
    }

    /** 兼容旧调用方：自定义过滤同样属于已开启。 */
    public static boolean isVideoPurify() {
        return getVideoPurifyMode() != VIDEO_PURIFY_OFF;
    }

    /** 长按倍速值，未设置时默认 3.0；已保存的选择保持不变。 */
    public static float getVideoSpeed() {
        return PrefsDataStore.getFloat(KEY_VIDEO_SPEED, DEFAULT_VIDEO_SPEED);
    }

    /** 设置页与播放页共用的长按倍速选项。 */
    public static List<Float> getVideoSpeedOptions() {
        return VIDEO_SPEED_OPTIONS;
    }

    /** 字幕开关，默认关 */
    public static boolean isSubtitleOpen() {
        return PrefsDataStore.getBoolean(KEY_SUBTITLE_OPEN, false);
    }

    /** 字幕字号，默认 -1（自动） */
    public static int getSubtitleTextSize() {
        return PrefsDataStore.getInt(KEY_SUBTITLE_TEXT_SIZE, -1);
    }

    /** 字幕时间延迟（毫秒），默认 0 */
    public static int getSubtitleTimeDelay() {
        return PrefsDataStore.getInt(KEY_SUBTITLE_TIME_DELAY, 0);
    }

    // ── 操作（内部校验 + 持久化 + 广播变更）──

    public static void setPlayType(int v) {
        if (getPlayType() == v) return;
        PrefsDataStore.put(KEY_PLAY_TYPE, v);
        fireChanged();
    }

    public static void setRenderType(int v) {
        if (getRenderType() == v) return;
        PrefsDataStore.put(KEY_PLAY_RENDER, v);
        fireChanged();
    }

    public static void setScaleType(int v) {
        if (getScaleType() == v) return;
        PrefsDataStore.put(KEY_PLAY_SCALE, v);
        fireChanged();
    }

    public static void setTimeStep(int v) {
        int val = Math.max(1, v);
        if (getTimeStep() == val) return;
        PrefsDataStore.put(KEY_PLAY_TIME_STEP, val);
        fireChanged();
    }

    public static void setPlayCacheEnabled(boolean on) {
        writeCacheConfig(on, null);
    }

    public static void setPreloadNextEnabled(boolean on) {
        if (isPreloadNextEnabled() == on) return;
        PrefsDataStore.put(KEY_PRELOAD_NEXT, on);
        fireChanged();
    }

    public static void setPreloadDurationS(int s) {
        int val = clamp(s, PRELOAD_DURATION_MIN_S, PRELOAD_DURATION_MAX_S);
        if (getPreloadDurationS() == val) return;
        PrefsDataStore.put(KEY_PRELOAD_DURATION, val);
        fireChanged();
    }

    public static void setCacheWhilePlay(boolean on) {
        writeCacheConfig(null, on);
    }

    public static void setCacheCapacityMb(int mb) {
        int val = clamp(mb, CACHE_CAPACITY_MIN_MB, CACHE_CAPACITY_MAX_MB);
        if (getCacheCapacityMb() == val) return;
        PrefsDataStore.put(KEY_PLAY_CACHE_CAPACITY, val);
        fireChanged();
    }

    public static void setBackgroundPlayType(int v) {
        int val = Math.max(0, Math.min(2, v));
        if (getBackgroundPlayType() == val) return;
        PrefsDataStore.put(KEY_BACKGROUND_PLAY_TYPE, val);
        fireChanged();
    }

    public static void setVideoPurifyMode(int mode) {
        if (mode < VIDEO_PURIFY_OFF || mode > VIDEO_PURIFY_CUSTOM) return;
        if (getVideoPurifyMode() == mode && PrefsDataStore.contains(KEY_VIDEO_PURIFY_MODE)) return;
        PrefsDataStore.put(KEY_VIDEO_PURIFY_MODE, mode);
        // Retain the old key for older backups/app versions; the new mode key is authoritative.
        PrefsDataStore.put(KEY_VIDEO_PURIFY, mode != VIDEO_PURIFY_OFF);
        fireChanged();
    }

    public static void setVideoPurify(boolean on) {
        setVideoPurifyMode(on ? VIDEO_PURIFY_FILTER : VIDEO_PURIFY_OFF);
    }

    /** 自定义过滤片段（HLS 分片 URL 子串），播放与下载共用同一份。 */
    public static List<String> getVideoPurifyCustomFragments() {
        return PurifyConfig.customFragments();
    }

    /** 首次打开自定义过滤片段页时调用：把出厂默认片段写入列表一次（之后随用户编辑）。 */
    public static void seedVideoPurifyDefaultFragmentsOnce() {
        PurifyConfig.seedDefaultFragmentsOnce();
    }

    /** 设置页/自定义过滤页写入；归一化后落盘并广播变更。 */
    public static void setVideoPurifyCustomFragments(List<String> fragments) {
        PurifyConfig.setCustomFragments(fragments);
        fireChanged();
    }

    /** 规则条数上限（界面与导入校验共用）。 */
    public static int getVideoPurifyMaxRules() {
        return PurifyConfig.MAX_FRAGMENT_COUNT;
    }

    /** 单条规则字数上限（界面与导入校验共用）。 */
    public static int getVideoPurifyMaxRuleLength() {
        return PurifyConfig.MAX_FRAGMENT_LENGTH;
    }

    /**
     * 合并导入的规则并落盘：现有规则在前、按大小写不敏感去重、总量不超上限。
     * 返回新增/重复/超限与合并后的总数，供界面如实提示；没有新增时不触发变更广播。
     */
    public static PurifyMergeResult mergeVideoPurifyCustomFragments(Collection<String> fragments) {
        PurifyConfig.MergeOutcome outcome = PurifyConfig.merge(
                PurifyConfig.customFragments(), fragments);
        if (outcome.getAdded() > 0) {
            PurifyConfig.setCustomFragments(outcome.getMerged());
            fireChanged();
        }
        return new PurifyMergeResult(outcome.getAdded(), outcome.getDuplicated(),
                outcome.getOverflow(), outcome.getMerged().size());
    }

    /**
     * 把出厂内置规则整份并回列表（已有的跳过）。内置规则只在首次/升级时自动并入一次，
     * 用户删光后不会因覆盖安装而回来，管理页空态用这个入口找回。
     */
    public static PurifyMergeResult restoreVideoPurifyDefaultFragments() {
        return mergeVideoPurifyCustomFragments(PurifyConfig.defaultFragments());
    }

    public static void setVideoSpeed(float v) {
        if (Float.compare(getVideoSpeed(), v) == 0 && PrefsDataStore.contains(KEY_VIDEO_SPEED)) return;
        PrefsDataStore.put(KEY_VIDEO_SPEED, v);
        fireChanged();
    }

    public static void setSubtitleOpen(boolean on) {
        if (isSubtitleOpen() == on) return;
        PrefsDataStore.put(KEY_SUBTITLE_OPEN, on);
        fireChanged();
    }

    public static void setSubtitleTextSize(int size) {
        if (getSubtitleTextSize() == size) return;
        PrefsDataStore.put(KEY_SUBTITLE_TEXT_SIZE, size);
        fireChanged();
    }

    public static void setSubtitleTimeDelay(int ms) {
        if (getSubtitleTimeDelay() == ms) return;
        PrefsDataStore.put(KEY_SUBTITLE_TIME_DELAY, ms);
        fireChanged();
    }

    // ── 订阅 ──

    public static void subscribe(Listener l) {
        if (l != null) listeners.add(l);
    }

    public static void unsubscribe(Listener l) {
        listeners.remove(l);
    }

    private static void fireChanged() {
        for (Listener l : listeners) {
            try {
                l.onConfigChanged();
            } catch (Throwable ignored) {
            }
        }
    }

    // ── 备份/恢复（BackupDialog 聚合各模块配置）──

    public static Map<String, Object> exportConfig() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put(KEY_PLAY_TYPE, getPlayType());
        cfg.put(KEY_PLAY_RENDER, getRenderType());
        cfg.put(KEY_PLAY_SCALE, getScaleType());
        cfg.put(KEY_PLAY_TIME_STEP, getTimeStep());
        PlayCacheMigration.Snapshot cache = readCacheSnapshot();
        cfg.put(KEY_PLAY_CACHE_ENABLED, cache.getEnabled());
        cfg.put(KEY_PRELOAD_NEXT, isPreloadNextEnabled());
        cfg.put(KEY_PRELOAD_DURATION, getPreloadDurationS());
        cfg.put(KEY_CACHE_WHILE_PLAY, cache.getWhilePlay());
        cfg.put(KEY_PLAY_CACHE_CAPACITY, getCacheCapacityMb());
        cfg.put(KEY_BACKGROUND_PLAY_TYPE, getBackgroundPlayType());
        cfg.put(KEY_VIDEO_PURIFY, isVideoPurify());
        cfg.put(KEY_VIDEO_PURIFY_MODE, getVideoPurifyMode());
        cfg.put(PurifyConfig.KEY_CUSTOM_FRAGMENTS, joinFragments(PurifyConfig.customFragments()));
        cfg.put(KEY_VIDEO_SPEED, getVideoSpeed());
        cfg.put(KEY_SUBTITLE_OPEN, isSubtitleOpen());
        cfg.put(KEY_SUBTITLE_TEXT_SIZE, getSubtitleTextSize());
        cfg.put(KEY_SUBTITLE_TIME_DELAY, getSubtitleTimeDelay());
        return cfg;
    }

    public static void importConfig(Map<String, Object> cfg) {
        if (cfg == null) return;
        Object v;
        if ((v = cfg.get(KEY_PLAY_TYPE)) instanceof Integer) setPlayType((Integer) v);
        if ((v = cfg.get(KEY_PLAY_RENDER)) instanceof Integer) setRenderType((Integer) v);
        if ((v = cfg.get(KEY_PLAY_SCALE)) instanceof Integer) setScaleType((Integer) v);
        if ((v = cfg.get(KEY_PLAY_TIME_STEP)) instanceof Integer) setTimeStep((Integer) v);
        // 先在备份边界归一，再覆盖本机；旧备份不能被本机已经存在的新键遮挡。
        Map<String, Boolean> cache = PlayCacheMigration.normalizeImport(cfg);
        if (!cache.isEmpty()) writeCacheConfig(cache.get(KEY_PLAY_CACHE_ENABLED), cache.get(KEY_CACHE_WHILE_PLAY));
        if ((v = cfg.get(KEY_PRELOAD_NEXT)) instanceof Boolean) setPreloadNextEnabled((Boolean) v);
        if ((v = cfg.get(KEY_PRELOAD_DURATION)) instanceof Number)
            setPreloadDurationS(((Number) v).intValue());
        if ((v = cfg.get(KEY_PLAY_CACHE_CAPACITY)) instanceof Number)
            setCacheCapacityMb(((Number) v).intValue());
        if ((v = cfg.get(KEY_BACKGROUND_PLAY_TYPE)) instanceof Integer) setBackgroundPlayType((Integer) v);
        boolean importedPurifyMode = false;
        if ((v = cfg.get(KEY_VIDEO_PURIFY_MODE)) instanceof Number) {
            double value = ((Number) v).doubleValue();
            int mode = (int) value;
            if (value == mode && mode >= VIDEO_PURIFY_OFF && mode <= VIDEO_PURIFY_CUSTOM) {
                setVideoPurifyMode(mode);
                importedPurifyMode = true;
            }
        }
        if (!importedPurifyMode && (v = cfg.get(KEY_VIDEO_PURIFY)) instanceof Boolean) {
            setVideoPurify((Boolean) v);
        }
        if ((v = cfg.get(PurifyConfig.KEY_CUSTOM_FRAGMENTS)) instanceof String) {
            PurifyConfig.setCustomFragments(
                    PurifyConfig.fromJoined((String) v));
        }
        if ((v = cfg.get(KEY_VIDEO_SPEED)) instanceof Number) setVideoSpeed(((Number) v).floatValue());
        if ((v = cfg.get(KEY_SUBTITLE_OPEN)) instanceof Boolean) setSubtitleOpen((Boolean) v);
        if ((v = cfg.get(KEY_SUBTITLE_TEXT_SIZE)) instanceof Integer) setSubtitleTextSize((Integer) v);
        if ((v = cfg.get(KEY_SUBTITLE_TIME_DELAY)) instanceof Integer) setSubtitleTimeDelay((Integer) v);
    }
}
