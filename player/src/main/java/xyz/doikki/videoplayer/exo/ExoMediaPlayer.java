package xyz.doikki.videoplayer.exo;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;

import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.common.VideoSize;

import java.io.IOException;
import java.util.Map;

import com.github.tvbox.osc.log.Category;
import com.github.tvbox.osc.log.LogStore;
import com.github.tvbox.osc.player.api.PlayConfig;

import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.PlaybackErrorReporter;
import xyz.doikki.videoplayer.player.PlaybackFailureKind;

/** DKVideoPlayer 的 Media3 ExoPlayer 内核，沿用类名以兼容现有工厂。 */
@UnstableApi
public class ExoMediaPlayer extends AbstractPlayer implements Player.Listener {

    protected Context mAppContext;
    protected ExoPlayer mMediaPlayer;
    protected MediaSource mMediaSource;
    protected ExoMediaSourceHelper mMediaSourceHelper;
    protected ExoTrackNameProvider trackNameProvider;
    private PlaybackParameters mSpeedPlaybackParameters;
    private boolean mIsPreparing;

    private LoadControl mLoadControl;
    private DefaultRenderersFactory mRenderersFactory;
    private DefaultTrackSelector mTrackSelector;

    private int errorCode = -100;
    private String path;
    private String sourceSummary = "未知来源";
    private String failedLoadUrl;
    private volatile PlaybackFailureKind failureKind = PlaybackFailureKind.UNKNOWN;
    private Map<String, String> headers;
    private String lastVideoFormatProbe;
    private String lastRenderedVideoProbe;
    private String lastAvailableTracksProbe;
    /** 记录实际失败请求；视频格式变化去重后写入业务日志。 */
    private final AnalyticsListener playbackProbe = new AnalyticsListener() {
        @Override
        public void onLoadError(EventTime eventTime, LoadEventInfo loadEventInfo,
                                MediaLoadData mediaLoadData, IOException error, boolean wasCanceled) {
            if (wasCanceled) return;
            Uri loadedUri = loadEventInfo.uri;
            if (loadedUri == null || loadedUri.toString().isEmpty()) {
                loadedUri = loadEventInfo.dataSpec == null ? null : loadEventInfo.dataSpec.uri;
            }
            if (loadedUri != null) failedLoadUrl = loadedUri.toString();
        }

        @Override
        public void onDownstreamFormatChanged(EventTime eventTime, MediaLoadData mediaLoadData) {
            if (mediaLoadData.trackType != C.TRACK_TYPE_VIDEO || mediaLoadData.trackFormat == null) return;
            Format format = mediaLoadData.trackFormat;
            String signature = format.width + "x" + format.height + "," + format.bitrate;
            if (signature.equals(lastVideoFormatProbe)) return;
            lastVideoFormatProbe = signature;
            String size = format.width > 0 && format.height > 0
                    ? format.width + "x" + format.height : "未知";
            String bitrate = format.bitrate > 0 ? format.bitrate + "bps" : "未知";
            LogStore.log(Category.PLAYER, "Media3 已加载视频格式: " + size + "，码率=" + bitrate);
        }
    };

    public ExoMediaPlayer(Context context) {
        mAppContext = context.getApplicationContext();
        mMediaSourceHelper = ExoMediaSourceHelper.getInstance(context);
    }

    @Override
    public void initPlayer() {
        if (mRenderersFactory == null) {
            mRenderersFactory = new DefaultRenderersFactory(mAppContext);
            // 规避部分设备/驱动(如魅族/Android16)异步 MediaCodec 在 surface 切换时的
            // "releaseOutputBuffer() is valid only at Executing states" 竞态崩溃, 退回同步队列
            mRenderersFactory.forceDisableMediaCodecAsynchronousQueueing();
            // 编解码异常时允许回退到其它解码器, 提升健壮性
            mRenderersFactory.setEnableDecoderFallback(true);
        }
        // 扩展渲染器(FFmpeg 音频软解)作为 MediaCodec 的兜底，硬件优先；参照 AVBox 的 EXTENSION_RENDERER_MODE_ON。
        mRenderersFactory.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        if (mTrackSelector == null) {
            mTrackSelector = new DefaultTrackSelector(mAppContext);
        }
        if (mLoadControl == null) {
            mLoadControl = buildLoadControl();
        }
        // 隧道播放依赖设备的音视频硬件同步实现，部分设备在 seek 后可能停在旧画面。
        // 默认走普通渲染路径，避免在线点播的历史续播和拖动进度触发此类兼容问题。
        mTrackSelector.setParameters(mTrackSelector.getParameters().buildUpon().setTunnelingEnabled(false));
        mMediaPlayer = new ExoPlayer.Builder(mAppContext)
                .setLoadControl(mLoadControl)
                .setRenderersFactory(mRenderersFactory)
                .setTrackSelector(mTrackSelector).build();

        // seek 一律落到"目标之前的关键帧"(PREVIOUS_SYNC),不做精确 seek:
        // Exo 对点播的默认 SeekParameters 是 EXACT —— seek 后视频渲染器必须从关键帧一路解码到目标位置
        // 才允许出画,这中间的帧全被丢弃,而音频帧很小、几步就能对齐到目标继续响,
        // 于是频繁拖动进度条时看到的就是"画面卡着不动、声音还在走"(上一次 seek 还没解码到目标,
        // 就被下一次 seek flush 掉,画面永远追不上)。PREVIOUS_SYNC 让采样队列直接从关键帧开始、
        // 解码出第一帧即出画,与 IJK 内核的口径一致(默认解码档带 fflags=fastseek +
        // enable-accurate-seek=0,同样是关键帧 seek),seek 精度也不会越过用户落点(只向前对齐)。
        mMediaPlayer.setSeekParameters(SeekParameters.PREVIOUS_SYNC);

        setOptions();

        mMediaPlayer.addListener(this);
        mMediaPlayer.addAnalyticsListener(playbackProbe);
    }

    /** 起播阈值：Media3 默认要攒够 2.5 秒内容才开播，起播自然比别的壳子慢半拍。 */
    private static final int START_BUFFER_MS = 1_200;
    /** 卡顿后恢复阈值：默认 5 秒太长，放到 2.4 秒（高于起播阈值，避免恢复时反复起停）。 */
    private static final int REBUFFER_MS = 2_400;

    /**
     * 播放缓存开关开启时放大当前播放的读-ahead 缓冲(min/max buffer),弱网下减少反复 rebuffer。
     * 起播/恢复阈值统一收紧到 {@link #START_BUFFER_MS} / {@link #REBUFFER_MS}:
     * 这两个值才是"首帧要等多久"的决定项,与读-ahead 缓冲量无关;默认的 2.5s/5s 会让慢源多等好几秒。
     */
    private static LoadControl buildLoadControl() {
        if (!PlayConfig.isPlayCacheEnabled()) {
            return new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                            DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                            DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                            START_BUFFER_MS,
                            REBUFFER_MS)
                    .build();
        }
        int minMs = Math.max(DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, 60_000);
        int maxMs = Math.max(minMs, 120_000);
        return new DefaultLoadControl.Builder()
                .setBufferDurationsMs(minMs, maxMs, START_BUFFER_MS, REBUFFER_MS)
                .build();
    }

    public DefaultTrackSelector getTrackSelector() {
        return mTrackSelector;
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        failureKind = PlaybackFailureKind.UNKNOWN;
        this.path = path;
        this.sourceSummary = PlaybackErrorReporter.source(path);
        this.headers = headers;
        lastVideoFormatProbe = null;
        lastRenderedVideoProbe = null;
        lastAvailableTracksProbe = null;
        failedLoadUrl = null;
        mMediaSource = null;
        // 走 SimpleCache 数据源的条件:master 开启且(边播边缓存 或 下一集预载)。
        // 下一集预载的字节落在同一份 SimpleCache,切集时必须同样走缓存数据源才能命中。
        // 本机回环地址必须排除:净化清单固定走 /purify.m3u8,内容每次起播都会变,
        // 一旦落盘,切集/换片会命中上一集的清单(画面还是上一个、分片鉴权过期后 403)。
        boolean useDiskCache = PlayConfig.isPlayCacheEnabled()
                && (PlayConfig.isCacheWhilePlay() || PlayConfig.isPreloadNextEnabled())
                && !isLocalLoopback(path);
        // 只开预载时允许命中已有缓存,不能因此继续把当前视频写入磁盘。
        mMediaSource = mMediaSourceHelper.getMediaSource(path, headers, useDiskCache, errorCode,
                PlayConfig.isCacheWhilePlay());
        LogStore.log(Category.PLAYER, "Media3 播放输入: 类型=" + mMediaSource.getClass().getSimpleName()
                + "，净化代理=" + (path != null && path.startsWith("http://127.0.0.1:")
                && path.contains("/purify.m3u8")) + "，自定义 UA=" + hasUserAgent(headers));
        errorCode = -1;
    }

    private static boolean hasUserAgent(Map<String, String> headers) {
        if (headers == null) return false;
        for (String key : headers.keySet()) {
            if ("User-Agent".equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    /** 本机回环地址(净化清单/本机代理入口):内容随每次起播变化,不能进入磁盘播放缓存。 */
    private static boolean isLocalLoopback(String path) {
        if (path == null || path.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(path);
            String host = uri.getHost();
            if (host == null) return false;
            return "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host)
                    || "::1".equals(host) || "[::1]".equals(host);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        failureKind = PlaybackFailureKind.UNKNOWN;
        path = null;
        headers = null;
        sourceSummary = "本地文件描述符";
        mMediaSource = null;
        PlaybackErrorReporter.failure("Media3", "设置本地文件", sourceSummary, "不支持文件描述符播放");
        if (mPlayerEventListener != null) mPlayerEventListener.onError();
    }

    @Override
    public void start() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.setPlayWhenReady(true);
    }

    @Override
    public void pause() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.setPlayWhenReady(false);
    }

    @Override
    public void stop() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.stop();
    }

    @Override
    public void prepareAsync() {
        if (mMediaPlayer == null) {
            PlaybackErrorReporter.failure("Media3", "准备播放", sourceSummary, "播放器未初始化");
            if (mPlayerEventListener != null) mPlayerEventListener.onError();
            return;
        }
        if (mMediaSource == null) {
            PlaybackErrorReporter.failure("Media3", "准备播放", sourceSummary, "媒体源为空或格式不支持");
            if (mPlayerEventListener != null) mPlayerEventListener.onError();
            return;
        }
        if (mSpeedPlaybackParameters != null) {
            mMediaPlayer.setPlaybackParameters(mSpeedPlaybackParameters);
        }
        mIsPreparing = true;
        mMediaPlayer.setMediaSource(mMediaSource);
        mMediaPlayer.prepare();
    }

    @Override
    public void reset() {
        failureKind = PlaybackFailureKind.UNKNOWN;
        if (mMediaPlayer != null) {
            mMediaPlayer.stop();
            mMediaPlayer.clearMediaItems();
            mMediaPlayer.setVideoSurface(null);
            mIsPreparing = false;
        }
        lastVideoFormatProbe = null;
        lastRenderedVideoProbe = null;
        lastAvailableTracksProbe = null;
        failedLoadUrl = null;
    }

    @Override
    public boolean isPlaying() {
        if (mMediaPlayer == null)
            return false;
        int state = mMediaPlayer.getPlaybackState();
        switch (state) {
            case Player.STATE_BUFFERING:
            case Player.STATE_READY:
                return mMediaPlayer.getPlayWhenReady();
            case Player.STATE_IDLE:
            case Player.STATE_ENDED:
            default:
                return false;
        }
    }

    @Override
    public void seekTo(long time) {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.seekTo(time);
    }

    @Override
    public void release() {
        failureKind = PlaybackFailureKind.UNKNOWN;
        final ExoPlayer player = mMediaPlayer;
        mMediaPlayer = null;
        lastRxBytes = -1;
        lastSampleTime = 0;
        smoothSpeed = -1;
        mIsPreparing = false;
        mSpeedPlaybackParameters = null;
        lastVideoFormatProbe = null;
        lastRenderedVideoProbe = null;
        lastAvailableTracksProbe = null;
        failedLoadUrl = null;
        if (player == null) return;
        final String summary = sourceSummary;
        Handler handler = new Handler(player.getApplicationLooper());
        Runnable releaseTask = () -> {
            try {
                player.removeListener(this);
            } catch (Throwable ignored) {
            }
            try {
                player.removeAnalyticsListener(playbackProbe);
            } catch (Throwable ignored) {
            }
            try {
                player.stop();
            } catch (Throwable ignored) {
            }
            // 这里不要再手动 setVideoSurface(null)：
            // - VideoView.release() 已在内核存活时通过 detachSurface() 安全解绑过 Surface；
            // - Media3 的 release() 内部会按 renderer→codec 的正确顺序清理 Surface/解码器；
            // - 手动解绑会走 MediaCodecVideoRenderer.setOutputSurfaceV23 →
            //   SynchronousMediaCodecAdapter.setOutputSurface → MediaCodec.native_setSurface，
            //   在部分 TV 盒子驱动(本类已 forceDisableMediaCodecAsynchronousQueueing 走同步队列)
            //   上是已知的 native SIGSEGV 点(崩溃线程 MediaCodec_loop)。
            try {
                player.release();
            } catch (Throwable error) {
                PlaybackErrorReporter.failure("Media3", "释放", summary, error);
            }
        };
        // Media3 要求所有 Player 访问都在 application looper 上(后台线程调用会被判为错误线程)。
        // 调用方在主线程时同步执行:播放页 onDestroyView 返回前内核即已释放,不留"已退出还在播"的窗口。
        // 代价:ExoPlayer.release() 会等内部播放/解码线程收尾(join),解码器卡死时主线程会随之阻塞;
        // 原异步方案(丢到模块级串行释放线程)正是为避开这一点。此改动需真机回归"卡死源退出播放页"场景。
        if (Looper.myLooper() == handler.getLooper()) releaseTask.run();
        else handler.post(releaseTask);
    }

    @Override
    public long getCurrentPosition() {
        if (mMediaPlayer == null)
            return 0;
        return mMediaPlayer.getCurrentPosition();
    }

    @Override
    public long getDuration() {
        if (mMediaPlayer == null)
            return 0;
        return mMediaPlayer.getDuration();
    }

    @Override
    public int getBufferedPercentage() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getBufferedPercentage();
    }

    @Override
    public void setSurface(Surface surface) {
        if (mMediaPlayer != null) {
            mMediaPlayer.setVideoSurface(surface);
        }
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (holder == null)
            setSurface(null);
        else
            setSurface(holder.getSurface());
    }

    @Override
    public void setVolume(float leftVolume, float rightVolume) {
        if (mMediaPlayer != null)
            mMediaPlayer.setVolume((leftVolume + rightVolume) / 2);
    }

    @Override
    public void setLooping(boolean isLooping) {
        if (mMediaPlayer != null)
            mMediaPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ALL : Player.REPEAT_MODE_OFF);
    }

    @Override
    public void setOptions() {
        //准备好就开始播放
        mMediaPlayer.setPlayWhenReady(true);
    }

    @Override
    public void setSpeed(float speed) {
        PlaybackParameters playbackParameters = new PlaybackParameters(speed);
        mSpeedPlaybackParameters = playbackParameters;
        if (mMediaPlayer != null) {
            mMediaPlayer.setPlaybackParameters(playbackParameters);
        }
    }

    @Override
    public float getSpeed() {
        if (mSpeedPlaybackParameters != null) {
            return mSpeedPlaybackParameters.speed;
        }
        return 1f;
    }

    private long lastRxBytes = -1;
    private long lastSampleTime = 0;
    /** 平滑后的下载速度(bytes/s):流量是突发式的,直接采样会在 0 与大数值间跳动,做一阶平滑 */
    private long smoothSpeed = -1;

    @Override
    public long getTcpSpeed() {
        if (mAppContext == null) {
            return 0;
        }
        // 统计本应用(Uid)接收字节数:避免整个设备的流量(其他应用)掺入导致网速跳动;
        // 个别 ROM 不支持 uid 统计时回退到设备总流量
        long total;
        try {
            long uidRx = TrafficStats.getUidRxBytes(mAppContext.getApplicationInfo().uid);
            total = uidRx == TrafficStats.UNSUPPORTED ? TrafficStats.getTotalRxBytes() : uidRx;
        } catch (Throwable th) {
            total = TrafficStats.getTotalRxBytes();
        }
        long time = System.currentTimeMillis();
        if (lastRxBytes < 0 || lastSampleTime == 0) {
            // 首次采样:只记录基线,返回 0,避免把"开机至今的平均流量"当网速闪一下
            lastRxBytes = total;
            lastSampleTime = time;
            return 0;
        }
        long dt = time - lastSampleTime;
        long diff = total - lastRxBytes;
        if (diff < 0) {
            diff = 0; // 流量计数被系统重置(重启/飞行模式等)
        }
        lastRxBytes = total;
        lastSampleTime = time;
        // 与 IJK 的 tcp_speed 语义一致:返回 bytes/s
        long sample = dt <= 0 ? 0 : diff * 1000 / dt;
        if (sample < 0) {
            sample = 0;
        }
        // 一阶平滑(约 1s 采样一次):缓冲间歇(如 Exo 边下边播的读空窗)速度不会瞬间掉零,显示更连续
        smoothSpeed = smoothSpeed < 0 ? sample : (smoothSpeed + sample) / 2;
        return smoothSpeed;
    }

    @Override
    public void onTracksChanged(Tracks tracks) {
        if (trackNameProvider == null)
            trackNameProvider = new ExoTrackNameProvider(mAppContext.getResources());
        int groups = 0;
        int formats = 0;
        int selected = 0;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
            groups++;
            formats += group.length;
            for (int i = 0; i < group.length; i++) {
                if (group.isTrackSelected(i)) selected++;
            }
        }
        String signature = groups + "," + formats + "," + selected;
        if (!signature.equals(lastAvailableTracksProbe)) {
            lastAvailableTracksProbe = signature;
            LogStore.log(Category.PLAYER, "Media3 视频轨: 组=" + groups + "，检测到格式=" + formats
                    + "，选择集格式=" + selected);
        }
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        if (mPlayerEventListener == null) return;
        if (mIsPreparing) {
            if (playbackState == Player.STATE_READY) {
                failureKind = PlaybackFailureKind.UNKNOWN;
                mPlayerEventListener.onPrepared();
                mPlayerEventListener.onInfo(MEDIA_INFO_RENDERING_START, 0);
                mIsPreparing = false;
            }
            return;
        }
        switch (playbackState) {
            case Player.STATE_BUFFERING:
                mPlayerEventListener.onInfo(MEDIA_INFO_BUFFERING_START, getBufferedPercentage());
                break;
            case Player.STATE_READY:
                mPlayerEventListener.onInfo(MEDIA_INFO_BUFFERING_END, getBufferedPercentage());
                break;
            case Player.STATE_ENDED:
                mPlayerEventListener.onCompletion();
                break;
            case Player.STATE_IDLE:
                break;
        }
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException error) {
        errorCode = error.errorCode;
        failureKind = PlaybackFailureKind.UNKNOWN;
        // 只有瞬时/可自愈的错误才值得再请求一次;403/404(状态码错误)、解析、解码、不支持类错误
        // 重试必然同样失败,且会把真实原因盖掉,必须直接透传。
        // path 在重试后被置空,天然保证"同一地址最多重试一次"。
        if (path != null && isRetryableError(error.errorCode)) {
            // 重试前留下原因:否则日志里只能看到最终那次失败,看不出"中途重试过"
            PlaybackErrorReporter.retrying("Media3", failureSource(error), describeFailure(error));
            String retryPath = path;
            try {
                setDataSource(retryPath, headers);
                path = null;
                prepareAsync();
                if (mMediaSource != null && mMediaPlayer != null) start();
            } catch (RuntimeException retryError) {
                path = null;
                failureKind = classifyFailure(error);
                PlaybackErrorReporter.failure("Media3", "重新请求播放源", sourceSummary, retryError);
                if (mPlayerEventListener != null) mPlayerEventListener.onError();
            }
            return;
        }
        failureKind = classifyFailure(error);
        PlaybackErrorReporter.failure("Media3", "播放回调", failureSource(error), describeFailure(error));
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onError();
        }
    }

    /**
     * 是否属于可重试的瞬时错误。
     *
     * <p>白名单而非黑名单:未归类的错误码一律直接透传,宁可让上层/日志看到真实原因,
     * 也不要再发一次注定失败的请求。
     *
     * <p>{@link PlaybackException#ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED} 必须留在可重试里:
     * ExoMediaSourceHelper 正是靠"重试时 setDataSource 带过去的 errorCode"改按 m3u8 容器再解一次
     * (见 ExoMediaSourceHelper#getMediaSource 的同名校验分支),去掉这次重试该兜底就失效了。
     */
    private static boolean isRetryableError(int errorCode) {
        switch (errorCode) {
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED:
            case PlaybackException.ERROR_CODE_TIMEOUT:
            case PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED:
                return true;
            default:
                return false;
        }
    }

    /** 错误码 + 直接原因的可读描述(日志用):把 403/404、解码失败等具体原因带出去 */
    private static String describeError(@NonNull PlaybackException error) {
        StringBuilder sb = new StringBuilder(error.getErrorCodeName())
                .append("(code=").append(error.errorCode).append(")");
        Throwable cause = error.getCause();
        if (cause != null) sb.append(' ').append(PlaybackErrorReporter.cause(cause));
        return sb.toString();
    }

    /** 仅按明确的 Media3 错误码分类；泛化 IO 与清单损坏不等于连接不可达。 */
    static PlaybackFailureKind classifyFailure(@NonNull PlaybackException error) {
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                && isAuthRejected(error)) {
            return PlaybackFailureKind.SOURCE_HTTP_REJECTED;
        }
        return classifyFailure(error.errorCode);
    }

    /** 源站以 401/403 拒绝:这类失败换一套请求头仍有成功机会,不算"地址不可达"。 */
    private static boolean isAuthRejected(@NonNull PlaybackException error) {
        Throwable cause = error.getCause();
        if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
            return isAuthRejectedCode(((HttpDataSource.InvalidResponseCodeException) cause).responseCode);
        }
        return false;
    }

    /** 纯静态、无 Android 依赖,便于 JVM 单测锁定 401/403 判定口径。 */
    static boolean isAuthRejectedCode(int responseCode) {
        return responseCode == 401 || responseCode == 403;
    }

    static PlaybackFailureKind classifyFailure(int errorCode) {
        switch (errorCode) {
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
                return PlaybackFailureKind.SOURCE_CONNECTION;
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
                return PlaybackFailureKind.ENGINE_COMPATIBILITY;
            default:
                return PlaybackFailureKind.UNKNOWN;
        }
    }

    @Override
    public PlaybackFailureKind playbackFailureKind() {
        return failureKind;
    }

    /** 优先记录本次实际加载失败的清单/分片地址，非取流错误仍使用播放入口。 */
    private String failureSource(@NonNull PlaybackException error) {
        if (error instanceof ExoPlaybackException
                && ((ExoPlaybackException) error).type == ExoPlaybackException.TYPE_SOURCE
                && failedLoadUrl != null) {
            return PlaybackErrorReporter.source(failedLoadUrl);
        }
        return sourceSummary;
    }

    private String describeFailure(@NonNull PlaybackException error) {
        String reason = describeError(error);
        String failedSource = failureSource(error);
        return failedSource.equals(sourceSummary) ? reason : reason + "，播放入口=" + sourceSummary;
    }

    @Override
    public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
        if (videoSize.width > 0 && videoSize.height > 0) {
            int bitrate = Format.NO_VALUE;
            if (mMediaPlayer != null) {
                for (Tracks.Group group : mMediaPlayer.getCurrentTracks().getGroups()) {
                    if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
                    for (int i = 0; i < group.length; i++) {
                        if (group.isTrackSelected(i)) {
                            bitrate = group.getTrackFormat(i).bitrate;
                            break;
                        }
                    }
                    if (bitrate > 0) break;
                }
            }
            String signature = videoSize.width + "x" + videoSize.height + "," + bitrate;
            if (!signature.equals(lastRenderedVideoProbe)) {
                lastRenderedVideoProbe = signature;
                LogStore.log(Category.PLAYER, "Media3 实际视频尺寸: " + videoSize.width + "x" + videoSize.height
                        + "，选中轨声明码率=" + (bitrate > 0 ? bitrate + "bps" : "未知"));
            }
        }
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onVideoSizeChanged(videoSize.width, videoSize.height);
            if (videoSize.unappliedRotationDegrees > 0) {
                mPlayerEventListener.onInfo(MEDIA_INFO_VIDEO_ROTATION_CHANGED, videoSize.unappliedRotationDegrees);
            }
        }
    }

}
