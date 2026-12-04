package xyz.doikki.videoplayer.player;

/** 播放失败类别；仅标记有明确证据的故障，避免把普通取流错误误判为地址不可达。 */
public enum PlaybackFailureKind {
    UNKNOWN,
    SOURCE_CONNECTION,
    /** 源站以 HTTP 401/403 拒绝请求(鉴权/防盗链)：通常可通过换请求头重试。 */
    SOURCE_HTTP_REJECTED,
    ENGINE_COMPATIBILITY
}
