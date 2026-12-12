package com.github.tvbox.osc.player;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.VideoView;

public class MyVideoView extends VideoView {

    /**
     * 视频真实尺寸到达时回调(起播、切集各一次;部分解码器还会再报一次校正值)。
     * <p>
     * 详情页预览要靠它在拿到尺寸后重排播放器高度/左栏宽度,减少上下黑边
     * (见 {@code ui.kit.PreviewPlayerSizing});doikki 的 VideoView 只把尺寸存在内部数组里,
     * 外部没有变更通知,所以这里补一个最小监听口。
     */
    public interface OnVideoSizeChangedListener {
        void onVideoSizeChanged(int videoWidth, int videoHeight);
    }

    private OnVideoSizeChangedListener mSizeListener;

    public MyVideoView(@NonNull Context context) {
        super(context, null);
    }

    public MyVideoView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs, 0);
    }

    public MyVideoView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) {
        mSizeListener = listener;
    }

    @Override
    public void onVideoSizeChanged(int videoWidth, int videoHeight) {
        super.onVideoSizeChanged(videoWidth, videoHeight);
        OnVideoSizeChangedListener listener = mSizeListener;
        if (listener != null) listener.onVideoSizeChanged(videoWidth, videoHeight);
    }

    public AbstractPlayer getMediaPlayer() {
        return mMediaPlayer;
    }

    /**
     * 把「遮挡上一集残帧」的遮罩挂到画面之上、控制器之下。
     * <p>
     * 若让它当 {@code MyVideoView} 在宿主布局里的兄弟节点，它会整块盖住控制器：
     * 起播阶段右上角设置入口、锁定键、底部操作栏既看不见也点不到
     * （用户口径 2026-12-05「视频没加载出来前所有控件都不显示，设置里很多选项那时就能点」）。
     * 挂进播放器容器后就只挡画面，控制器仍在最上层，遮罩显隐与控件可用性互不干扰。
     * 需在 {@link #setVideoController} 之后调用，才能把控制器重新提到最前。
     */
    public void setRenderCoverView(View cover) {
        if (cover == null || mPlayerContainer == null) return;
        ViewGroup parent = (ViewGroup) cover.getParent();
        if (parent != null) parent.removeView(cover);
        mPlayerContainer.addView(cover, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (mVideoController != null) mVideoController.bringToFront();
    }

}
