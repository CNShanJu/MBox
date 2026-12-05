package com.github.tvbox.osc.player.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.content.ContextCompat;

import com.github.tvbox.osc.R;

/**
 * 手势滑动调节的浮层提示：上下滑调音量/亮度时，在画面中央显示「图标 + 细进度条 + 百分比」的一行黑色胶囊。
 * <p>
 * 取代原来那个无背景、200×100dp 的纯文字 TextView（白字直接叠在画面上，亮画面上几乎看不清，
 * 也看不出当前值占满量程的比例）。背景取 {@code player_overlay_bg}，与双击快进、进度提示、
 * 暂停播放等浮层同色（2026-12 起统一为黑色，压暗画面保证白字可读）。
 * <p>
 * 自绘的原因：不需要额外布局层级、不受控制器可见性影响，滑动手势每帧刷新重绘也足够轻。
 * 尺寸固定（wrap_content 由 {@link #onMeasure} 兜住），显示后约 0.9 秒淡出；
 * 滑动过程中每次 {@link #show(int, int)} 都会重置计时并重绘，所以手感是"松手后才开始计时消失"。
 */
public final class GestureSlideHudView extends View {

    /** 音量（右半屏上下滑） */
    public static final int TYPE_VOLUME = 1;
    /** 亮度（左半屏上下滑） */
    public static final int TYPE_BRIGHTNESS = 2;

    /** 松手后停留时长：与双击反馈的 1 秒接近，短于它会显得提示一闪而过 */
    private static final long HOLD_MS = 900L;
    private static final long FADE_MS = 180L;

    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF panelRect = new RectF();
    private final RectF trackRect = new RectF();
    private final RectF barRect = new RectF();
    private final Rect iconBounds = new Rect();
    private final Drawable volumeIcon;
    private final Drawable brightnessIcon;

    private int type = TYPE_VOLUME;
    private int percent;

    private final Runnable hideTask = () -> animate()
            .alpha(0f)
            .setDuration(FADE_MS)
            .withEndAction(() -> setVisibility(GONE))
            .start();

    public GestureSlideHudView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        panelPaint.setColor(ContextCompat.getColor(context, R.color.player_overlay_bg));
        trackPaint.setColor(ContextCompat.getColor(context, R.color.player_hud_track));
        barPaint.setColor(Color.WHITE);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        volumeIcon = AppCompatResources.getDrawable(context, R.drawable.ic_volume_slide);
        brightnessIcon = AppCompatResources.getDrawable(context, R.drawable.ic_brightness_slide);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(GONE);
    }

    /** 滑动过程中调用：显示并把百分比刷到最新，同时重置自动隐藏计时 */
    void show(int type, int percent) {
        this.type = type == TYPE_BRIGHTNESS ? TYPE_BRIGHTNESS : TYPE_VOLUME;
        this.percent = Math.max(0, Math.min(100, percent));
        removeCallbacks(hideTask);
        animate().cancel();
        setAlpha(1f);
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        invalidate();
        postDelayed(hideTask, HOLD_MS);
    }

    /** 手势被打断/结束时立即收起（走完淡出，不硬切） */
    void hideNow() {
        removeCallbacks(hideTask);
        if (getVisibility() != VISIBLE) return;
        animate().cancel();
        animate()
                .alpha(0f)
                .setDuration(FADE_MS)
                .withEndAction(() -> setVisibility(GONE))
                .start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // 固定尺寸：布局里用 wrap_content，避免各控制器布局再抄一遍宽高
        setMeasuredDimension(dp(168), dp(48));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        // 高度 48dp → 圆角取一半，整块是一枚胶囊
        float radius = h / 2f;
        panelRect.set(0, 0, w, h);
        canvas.drawRoundRect(panelRect, radius, radius, panelPaint);

        // 单行布局: 图标 | 细进度条 | 百分比(数字右对齐到固定槽位,百分比位数变化时进度条宽度不抖)
        float pad = dp(14);
        int iconSize = dp(20);
        float iconTop = (h - iconSize) / 2f;
        Drawable icon = type == TYPE_BRIGHTNESS ? brightnessIcon : volumeIcon;
        if (icon != null) {
            iconBounds.set((int) pad, (int) iconTop, (int) (pad + iconSize), (int) (iconTop + iconSize));
            icon.setBounds(iconBounds);
            icon.draw(canvas);
        }

        textPaint.setTextSize(sp(14));
        String text = percent + "%";
        float textSlot = textPaint.measureText("100%");
        float textRight = w - pad;
        float textWidth = textPaint.measureText(text);
        float baseline = h / 2f - (textPaint.ascent() + textPaint.descent()) / 2f;
        canvas.drawText(text, textRight - textWidth, baseline, textPaint);

        float barHeight = dp(4);
        float barLeft = pad + iconSize + dp(10);
        float barRight = textRight - textSlot - dp(10);
        float barTop = (h - barHeight) / 2f;
        trackRect.set(barLeft, barTop, barRight, barTop + barHeight);
        float barRadius = barHeight / 2f;
        canvas.drawRoundRect(trackRect, barRadius, barRadius, trackPaint);
        if (percent > 0) {
            float filled = trackRect.width() * percent / 100f;
            float minWidth = barHeight; // 极小音量时也画成一个圆点，避免出现负宽度
            filled = Math.max(minWidth, filled);
            barRect.set(trackRect.left, trackRect.top, trackRect.left + filled, trackRect.bottom);
            canvas.drawRoundRect(barRect, barRadius, barRadius, barPaint);
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private float sp(float value) {
        return value * getResources().getDisplayMetrics().scaledDensity;
    }
}
