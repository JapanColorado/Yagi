package dev.russell.yagi.view

import dev.russell.yagi.core.feed.util.VideoModeUtils
import dev.russell.yagi.common.util.ImageUtils.getColoredDrawable
import dev.russell.yagi.common.util.ImageUtils.getColoredVectorDrawable
import dev.russell.yagi.common.util.Timber
import dev.russell.yagi.common.util.Util.dp2Px
import android.animation.Animator
import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import androidx.annotation.Keep
import androidx.core.view.ViewCompat
import dev.russell.yagi.theme.ThemeStore.Companion.accentColor
import dev.russell.yagi.theme.util.ATHUtil.isWindowBackgroundDark
import dev.russell.yagi.theme.util.ATHUtil.resolveColor
import dev.russell.yagi.theme.util.ColorUtil.adjustAlpha
import dev.russell.yagi.R
import dev.russell.yagi.actionbuttons.ItemActionButton
import dev.russell.yagi.core.pref.UsageStatistics
import dev.russell.yagi.core.service.playback.PlaybackService
import dev.russell.yagi.core.storage.DBTasks
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.core.util.IntentUtils.sendLocalBroadcast
import dev.russell.yagi.core.util.NetworkUtils
import dev.russell.yagi.core.util.playback.PlaybackServiceStarter
import dev.russell.yagi.dialog.UseStreamConfirmDialog
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.util.PlaylistPlayback
import android.app.Activity
import java.util.*

/* renamed from: fm.player.ui.customviews.PlayPauseProgressButton */ /* loaded from: classes2.dex */
class PlayPauseProgressButton : View, ItemActionButton {
    private var mBackgroundBitmap: Bitmap? = null
    private val mBackgroundBitmapOverlayPaint = Paint()
    private val mBackgroundBitmapPaint = Paint()
    val mBufferingPaint = Paint()
    private var mCircleFillPaint: Paint? = null
    private var mCircleProgressObjectAnimator: ObjectAnimator? = null
    private val mCircleRingPaint = Paint()
    private val mCircleRingProgressPaint = Paint()
    private var mCircleRingWidth = 0

    /** Drawn as a filled circle whose ring shows only what was played ([setAccentDefaultTheme]). */
    private var mTonal = false
    private var mDrawableSize = 0
    private val mInnerPaint = Paint()
    private var mInnerSize = 0
    private var mIsAnimatedPlayPauseDrawable = false
    private var mIsBuffering = false
    private var mIsDownloading = false
    private var mIsPaused = false
    var isPlayed = false
        private set
    var isPlaying = false
        private set
    private var mLastTime: Long = 0
    private var mPauseDrawable: Drawable? = null
    var mPercenateTextSize = 0
    var mPercenateTextSize100 = 0
    private val mPercentageTextPaint = Paint()
    private var mPlayDrawable: Drawable? = null
    private var mPlayPauseAnimator: Animator? = null
    private var mPlayPauseDrawable: PlayPauseDrawable? = null
    private var mPlayedDrawable: Drawable? = null
    private val mProgressPaint = Paint()
    private val mProgressRingPaint = Paint()
    private val mPulseRingPaint = Paint()
    private val mSelectorPaint = Paint()
    private var mShadowPaint: Paint? = null
    private var mShowCircleShadow = false
    private var mShowInnerBorder = false
    private var mStopDrawable: Drawable? = null
    private val mThrobPaint = Paint()
    private val mMax = 100
    private var mProgress = 0
    private var mAnimationFrame = 0.0f
    private var mPulsingAnimation = true
    private val mTempPaint = Paint()
    private val mTempRect = Rect()
    private val mTempRectF = RectF()
    private var mCircleRingColor = 0
    private val mInnerStrokeWitdh = 4
    private var mCircleProgress = 100.0f
    private val mStartAngle = -90
    private var mPlayPauseRedrawsEnabled = true
    private var mIsShowProgressOnRing = true
    private var mIsDrawFullCircleFill = false
    private var mForceDrawPause = false
    private var mIsShowCircleRingWithProgressOnly = false

    constructor(context: Context?) : super(context) {
        init(null)
    }

    private fun drawBufferingPulseAnimation(canvas: Canvas) {
        val d: Double
        val width = width.toFloat()
        val height = height.toFloat()
        Math.min(width, height)
        val f = mInnerSize * 0.55f
        canvas.save()
        canvas.translate(width / 2.0f, height / 2.0f)
        val f2 = mAnimationFrame % 122.0f
        d = if (f2 <= 60.0f) {
            Math.cos(f2 * 3.141592653589793 / 60.0f)
        } else {
            Math.cos((1.0f - (f2 - 60.0f) / 60.0f) * 3.141592653589793)
        }
        canvas.drawCircle(
            0.0f,
            0.0f,
            ((0.5f - d.toFloat() * 0.5f) * 0.23000002f + 1.0f) * f,
            mThrobPaint
        )
        val cos =
            0.5f - Math.cos(mAnimationFrame % 80.0f * 3.141592653589793 / 79.0).toFloat() * 0.5f
        mPulseRingPaint.alpha = ((1.0f - cos) * 255.0f).toInt()
        canvas.drawCircle(0.0f, 0.0f, (0.43f * cos + 0.9f) * f, mPulseRingPaint)
        canvas.restore()
        val rectF = mTempRectF
        val i = mInnerSize
        rectF[-0.5f, -0.5f, i + 0.5f] = i + 0.5f
        mTempRectF.offset(
            ((getWidth() - mInnerSize) / 2).toFloat(),
            ((getHeight() - mInnerSize) / 2).toFloat()
        )
        var f3 = (mProgress * 360 / mMax).toFloat()
        if (mCircleFillPaint != null) {
            drawCircleFill(canvas, f3)
        }
        if (f3 < 5.0f) {
            f3 = 5.0f
        }
        drawProgress(canvas, f3)
    }

    private fun drawCircleFill(canvas: Canvas, f: Float) {
        val circleFillPaint = mCircleFillPaint ?: return
        if (mIsShowProgressOnRing || mIsDrawFullCircleFill) {
            canvas.drawArc(mTempRectF, -90.0f, 360.0f, true, circleFillPaint)
        } else {
            canvas.drawArc(mTempRectF, f - 90.0f, 360.0f - f, true, circleFillPaint)
        }
    }

    private fun drawDownloading(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        val rectF = mTempRectF
        val i = mInnerSize
        rectF[-0.5f, -0.5f, i + 0.5f] = i + 0.5f
        mTempRectF.offset(
            ((getWidth() - mInnerSize) / 2).toFloat(),
            ((getHeight() - mInnerSize) / 2).toFloat()
        )
        val f = (mProgress * 360 / mMax).toFloat()
        if (mCircleFillPaint != null) {
            drawCircleFill(canvas, f)
        }
        drawProgress(canvas, f)
        if (mCircleRingWidth > 0 && !mIsShowProgressOnRing) {
            canvas.drawCircle(
                (getWidth() / 2).toFloat(),
                (getHeight() / 2).toFloat(),
                (mInnerSize / 2).toFloat(),
                mCircleRingPaint
            )
        }
        canvas.save()
        canvas.translate(width / 2.0f, height / 2.0f)
        val rect = Rect()
        val l = m30854l(StringBuilder(), mProgress, "%")
        mPercentageTextPaint.textSize =
            (if (mProgress < 100) mPercenateTextSize else mPercenateTextSize100).toFloat()
        mPercentageTextPaint.getTextBounds(l, 0, l.length, rect)
        canvas.drawText(
            l,
            (0 - (rect.right - rect.left) / 2).toFloat(),
            ((mPercentageTextPaint.ascent() + mPercentageTextPaint.descent()) * -1.0f / 2.0f).toInt()
                .toFloat(),
            mPercentageTextPaint
        )
        canvas.restore()
    }

    private fun drawPaused(canvas: Canvas) {
        val rectF = mTempRectF
        val i = mInnerSize
        rectF[-0.5f, -0.5f, i + 0.5f] = i + 0.5f
        mTempRectF.offset(
            ((width - mInnerSize) / 2).toFloat(),
            ((height - mInnerSize) / 2).toFloat()
        )
        val f = (mProgress * 360 / mMax).toFloat()
        if (mCircleFillPaint != null) {
            drawCircleFill(canvas, f)
        }
        drawProgress(canvas, f)
    }

    private fun drawPlayingNoAnimation(canvas: Canvas) {
        val rectF = mTempRectF
        val i = mInnerSize
        rectF[-0.5f, -0.5f, i + 0.5f] = i + 0.5f
        mTempRectF.offset(
            ((width - mInnerSize) / 2).toFloat(),
            ((height - mInnerSize) / 2).toFloat()
        )
        val f = (mProgress * 360 / mMax).toFloat()
        if (mCircleFillPaint != null) {
            drawCircleFill(canvas, f)
        }
        drawProgress(canvas, f)
    }

    private fun drawProgress(canvas: Canvas, f: Float) {
        if (mTonal) {
            // an arc along the circle's edge for what was played; nothing for unplayed and finished
            if (f > 5.0f && f < 360.0f) {
                val inset = mCircleRingWidth / 2.0f
                mTempRectF.inset(inset, inset)
                canvas.drawArc(mTempRectF, -90.0f, f, false, mCircleRingPaint)
                mTempRectF.inset(-inset, -inset)
            }
            return
        }
        if (mIsShowProgressOnRing) {
            if (f > 0.0f) {
                val iArr = intArrayOf(0, mProgressRingPaint.color)
                val f2 = f / 360.0f
                var f3 = 0.25f
                if (f2 < 0.25f) {
                    f3 = f2 * 0.25f / 0.25f
                }
                val sweepGradient = SweepGradient(
                    mTempRectF.centerX(),
                    mTempRectF.centerY(),
                    iArr,
                    floatArrayOf(f2, f2 + f3)
                )
                val matrix = Matrix()
                matrix.setRotate(-90.0f, mTempRectF.centerX(), mTempRectF.centerY())
                sweepGradient.setLocalMatrix(matrix)
                mProgressRingPaint.shader = sweepGradient
            } else {
                mProgressRingPaint.shader = null
            }
            canvas.drawArc(mTempRectF, -90.0f, -(360.0f - f), false, mProgressRingPaint)
            return
        }
        canvas.drawArc(mTempRectF, -90.0f, f, true, mProgressPaint)
    }

    /* JADX WARN: Finally extract failed */
    private fun init(attributeSet: AttributeSet?) {
        val i: Int
        if (!isInEditMode) {
            val resources = resources
            val obtainStyledAttributes = context.theme.obtainStyledAttributes(
                attributeSet,
                R.styleable.PlayPauseProgressButton,
                0,
                0
            )
            val dimensionPixelSize = obtainStyledAttributes.getDimensionPixelSize(
                R.styleable.PlayPauseProgressButton_pauseBarWidth, dp2Px(
                    context, 8f
                )
            )
            val dimensionPixelSize2 = obtainStyledAttributes.getDimensionPixelSize(
                R.styleable.PlayPauseProgressButton_pauseBarHeight, dp2Px(
                    context, 26f
                )
            )
            val dimensionPixelSize3 = obtainStyledAttributes.getDimensionPixelSize(
                R.styleable.PlayPauseProgressButton_pauseBarDistance, dp2Px(
                    context, 6f
                )
            )
            mIsShowProgressOnRing = obtainStyledAttributes.getBoolean(
                R.styleable.PlayPauseProgressButton_showProgressOnRing,
                mIsShowProgressOnRing
            )
            mIsDrawFullCircleFill = obtainStyledAttributes.getBoolean(
                R.styleable.PlayPauseProgressButton_circleFillDrawFullCircle,
                mIsDrawFullCircleFill
            )
            val playPauseDrawable = PlayPauseDrawable(
                context,
                dimensionPixelSize,
                dimensionPixelSize2,
                dimensionPixelSize3
            )
            mPlayPauseDrawable = playPauseDrawable
            playPauseDrawable.callback = this
            playPauseDrawable.setSource(TAG)
            val color = resources.getColor(R.color.gray_3)
            val accentColor = accentColor(context)
            val themedColor =
                getResources().getColor(R.color.fullscreen_player_play_pause_pause_throb)
            val accentColor2 = accentColor(context)
            val themedColor2 =
                getResources().getColor(R.color.play_pause_progress_button_selector_dark)
            try {
                mPlayDrawable =
                    obtainStyledAttributes.getDrawable(R.styleable.PlayPauseProgressButton_playIconSrc)
                val color2 = obtainStyledAttributes.getColor(
                    R.styleable.PlayPauseProgressButton_playPauseIconColor,
                    -1
                )
                mPauseDrawable =
                    obtainStyledAttributes.getDrawable(R.styleable.PlayPauseProgressButton_pauseIconSrc)
                if (color2 != -1) {
                    mPlayDrawable = mPlayDrawable?.let { getColoredDrawable(it, color2) }
                    mPauseDrawable = mPauseDrawable?.let { getColoredDrawable(it, color2) }
                }
                var dimensionPixelSize4 = obtainStyledAttributes.getDimensionPixelSize(
                    R.styleable.PlayPauseProgressButton_iconSize,
                    0
                )
                mInnerSize = obtainStyledAttributes.getDimensionPixelSize(
                    R.styleable.PlayPauseProgressButton_innerSize,
                    resources.getDimensionPixelOffset(R.dimen.episode_item_play_pause_inner_size)
                )
                mCircleRingWidth = obtainStyledAttributes.getDimensionPixelSize(
                    R.styleable.PlayPauseProgressButton_circleRingWidth,
                    0
                )
                val color3 = obtainStyledAttributes.getColor(
                    R.styleable.PlayPauseProgressButton_progressColorPaused,
                    color
                )
                mShowCircleShadow = obtainStyledAttributes.getBoolean(
                    R.styleable.PlayPauseProgressButton_showCircleShadow,
                    false
                )
                val f = obtainStyledAttributes.getFloat(
                    R.styleable.PlayPauseProgressButton_circleShadowRadius,
                    20.0f
                )
                val integer = obtainStyledAttributes.getInteger(
                    R.styleable.PlayPauseProgressButton_circleShadowAlpha,
                    180
                )
                mShowInnerBorder = obtainStyledAttributes.getBoolean(
                    R.styleable.PlayPauseProgressButton_showInnerBorder,
                    false
                )
                mCircleRingColor = obtainStyledAttributes.getColor(
                    R.styleable.PlayPauseProgressButton_circleRingColor,
                    mCircleRingColor
                )
                val color4 = obtainStyledAttributes.getColor(
                    R.styleable.PlayPauseProgressButton_throbColor,
                    themedColor
                )
                val color5 = obtainStyledAttributes.getColor(
                    R.styleable.PlayPauseProgressButton_pulseRingColor,
                    accentColor2
                )
                val color6 = obtainStyledAttributes.getColor(
                    R.styleable.PlayPauseProgressButton_selectorColor,
                    themedColor2
                )
                mPulsingAnimation = obtainStyledAttributes.getBoolean(
                    R.styleable.PlayPauseProgressButton_showPulsingAnimation,
                    true
                )
                val z = obtainStyledAttributes.getBoolean(
                    R.styleable.PlayPauseProgressButton_clickable,
                    true
                )
                val z2 = obtainStyledAttributes.getBoolean(
                    R.styleable.PlayPauseProgressButton_focusable,
                    true
                )
                mAnimationFrame = 0.0f
                if (API_17) {
                    i = accentColor
                    mLastTime = SystemClock.elapsedRealtimeNanos()
                } else {
                    i = accentColor
                    mLastTime = SystemClock.elapsedRealtime() * 1000000
                }
                mPlayDrawable?.callback = this
                mPauseDrawable?.callback = this
                val drawable = resources.getDrawable(R.drawable.ic_played)
                mPlayedDrawable = drawable
                drawable.callback = this
                mStopDrawable = mPauseDrawable
                if (dimensionPixelSize4 <= 0) {
                    dimensionPixelSize4 = mPlayDrawable?.intrinsicWidth ?: 0
                }
                mDrawableSize = dimensionPixelSize4
                mSelectorPaint.color = color6
                mSelectorPaint.isAntiAlias = true
                mCircleRingPaint.color = mCircleRingColor
                mCircleRingPaint.isAntiAlias = true
                mCircleRingPaint.strokeWidth = mCircleRingWidth.toFloat()
                mCircleRingPaint.style = Paint.Style.STROKE
                mCircleRingProgressPaint.color = adjustAlpha(
                    mCircleRingColor, if (isWindowBackgroundDark(
                            context
                        )
                    ) 0.5f else 0.3f
                )
                mCircleRingProgressPaint.isAntiAlias = true
                mCircleRingProgressPaint.strokeWidth = mCircleRingWidth.toFloat()
                mCircleRingProgressPaint.style = Paint.Style.STROKE
                if (mShowCircleShadow) {
                    mCircleRingPaint.setShadowLayer(2.0f, 0.0f, 0.0f, -16777216)
                    val paint4 = Paint()
                    mShadowPaint = paint4
                    paint4.style = Paint.Style.FILL
                    paint4.color = 0
                    paint4.setShadowLayer(f, 0.0f, 0.0f, Color.argb(integer, 0, 0, 0))
                    setLayerType(LAYER_TYPE_SOFTWARE, null)
                }
                mBufferingPaint.isAntiAlias = true
                mBufferingPaint.color = i
                mProgressPaint.color = color3
                mProgressPaint.isAntiAlias = true
                setProgressRingColor(mCircleRingColor)
                mProgressRingPaint.isAntiAlias = true
                mProgressRingPaint.strokeWidth = mCircleRingWidth.toFloat()
                mProgressRingPaint.strokeCap = Paint.Cap.SQUARE
                mProgressRingPaint.style = Paint.Style.STROKE
                mThrobPaint.color = color4
                mThrobPaint.isAntiAlias = true
                mPulseRingPaint.color = color5
                mPulseRingPaint.isAntiAlias = true
                mPulseRingPaint.strokeWidth = 6.0f
                mPulseRingPaint.style = Paint.Style.STROKE
                mTempPaint.isAntiAlias = true
                mPercenateTextSize = resources.getDimensionPixelSize(R.dimen.text_size_micro)
                mPercenateTextSize100 =
                    resources.getDimensionPixelSize(R.dimen.text_size_xsuper_micro)
                mPercentageTextPaint.textSize = mPercenateTextSize.toFloat()
                mPercentageTextPaint.isFakeBoldText = true
                mPercentageTextPaint.isAntiAlias = true
                mInnerPaint.style = Paint.Style.STROKE
                mInnerPaint.isDither = true
                mInnerPaint.isAntiAlias = true
                mInnerPaint.color = Color.parseColor("#44222222")
                mInnerPaint.strokeWidth = mInnerStrokeWitdh.toFloat()
                isClickable = z
                isFocusable = z2
                setButtonContentDescription()
            } finally {
                obtainStyledAttributes.recycle()
            }
        }
    }

    private fun setButtonContentDescription() {
        contentDescription =
            resources.getString(if (isPlaying) R.string.pause_label else R.string.play_label)
    }

    private fun setProgressRingColor(i: Int) {
        mProgressRingPaint.color = i
    }

    fun cancelCircleProgressAnimation() {
        val objectAnimator = mCircleProgressObjectAnimator
        objectAnimator?.cancel()
    }

    fun drawPause() {
        val playPauseDrawable = mPlayPauseDrawable
        if (playPauseDrawable != null) {
            playPauseDrawable.drawPause()
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    // android.view.View
    public override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (!isInEditMode) {
            mPlayDrawable?.let { if (it.isStateful) it.state = drawableState }
            mPauseDrawable?.let { if (it.isStateful) it.state = drawableState }
            mPlayedDrawable?.let { if (it.isStateful) it.state = drawableState }
            mStopDrawable?.let { if (it.isStateful) it.state = drawableState }
            invalidate()
        }
    }

    fun forceDrawPauseIcon(z: Boolean) {
        mForceDrawPause = z
        invalidate()
    }

    var progress: Int
        get() = mProgress
        set(i) {
            if (i > mMax || i < 0) {
                val locale = Locale.US
                Timber.d(
                    String.format(
                        locale,
                        "PlayPauseButton setProgress Progress (%d) must be between %d and %d",
                        Integer.valueOf(i),
                        0,
                        Integer.valueOf(
                            mMax
                        )
                    ), IllegalArgumentException(
                        String.format(
                            locale,
                            "PlayPauseButton Progress (%d) must be between %d and %d",
                            Integer.valueOf(i),
                            0,
                            Integer.valueOf(
                                mMax
                            )
                        )
                    ), true
                )
            } else if (mProgress != i) {
                mProgress = i
                invalidate()
            }
        }

    fun getRoundedShape(bitmap: Bitmap): Bitmap {
        val i = mInnerSize
        val createBitmap = Bitmap.createBitmap(i, i, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(createBitmap)
        val path = Path()
        val f = i.toFloat()
        val f2 = i.toFloat()
        path.addCircle(
            (f - 1.0f) / 2.0f,
            (f2 - 1.0f) / 2.0f,
            Math.min(f, f2) / 2.0f,
            Path.Direction.CCW
        )
        canvas.clipPath(path)
        canvas.drawBitmap(
            bitmap,
            Rect(
                bitmap.width / 4 + 0,
                bitmap.height / 4 + 0,
                bitmap.width - bitmap.width / 4,
                bitmap.height - bitmap.height / 4
            ),
            Rect(0, 0, i, i),
            null as Paint?
        )
        return createBitmap
    }

    // android.view.View
    public override fun onDraw(canvas: Canvas) {
        val drawable: Drawable?
        val j: Long
        super.onDraw(canvas)
        if (!isInEditMode) {
            if (mShowCircleShadow) {
                if (mIsShowProgressOnRing) {
                    val rectF = mTempRectF
                    val i = mInnerSize
                    rectF[6.5f, -0.5f, i - 6.5f] = i + 0.5f
                } else {
                    val rectF2 = mTempRectF
                    val i2 = mInnerSize
                    rectF2[-0.5f, -0.5f, i2 + 0.5f] = i2 + 0.5f
                }
                mTempRectF.offset(
                    ((width - mInnerSize) / 2).toFloat(),
                    ((height - mInnerSize) / 2).toFloat()
                )
                mShadowPaint?.let { canvas.drawArc(mTempRectF, 0.0f, 360.0f, true, it) }
            }
            if (mIsDownloading) {
                drawDownloading(canvas)
                return
            }
            val rect = mTempRect
            val i3 = mDrawableSize
            var z = false
            rect[0, 0, i3] = i3
            mTempRect.offset((width - mDrawableSize) / 2, (height - mDrawableSize) / 2)
            val bitmap = mBackgroundBitmap
            if (bitmap != null) {
                canvas.drawBitmap(
                    bitmap,
                    (width / 2 - mInnerSize / 2).toFloat(),
                    (height / 2 - mInnerSize / 2).toFloat(),
                    mBackgroundBitmapPaint
                )
                canvas.drawCircle(
                    (width / 2).toFloat(),
                    (height / 2).toFloat(),
                    (mInnerSize / 2).toFloat(),
                    mBackgroundBitmapOverlayPaint
                )
            }
            if (isPlaying) {
                drawPlayingNoAnimation(canvas)
            } else {
                drawPaused(canvas)
            }
            if (mTonal) {
                // the filled circle needs no outline; drawProgress draws the played part
            } else if (mCircleRingWidth > 0) {
                if (mCircleProgress < 100.0f) {
                    val rectF3 = mTempRectF
                    val i4 = mInnerSize
                    rectF3[-0.5f, -0.5f, i4 + 0.5f] = i4 + 0.5f
                    mTempRectF.offset(
                        ((width - mInnerSize) / 2).toFloat(),
                        ((height - mInnerSize) / 2).toFloat()
                    )
                    val f = mCircleProgress * 360.0f / 100.0f
                    if (mIsShowCircleRingWithProgressOnly) {
                        canvas.drawArc(
                            mTempRectF,
                            mStartAngle.toFloat(),
                            -(360.0f - f),
                            false,
                            mCircleRingProgressPaint
                        )
                    } else {
                        canvas.drawCircle(
                            (width / 2).toFloat(),
                            (height / 2).toFloat(),
                            (mInnerSize / 2).toFloat(),
                            mCircleRingProgressPaint
                        )
                        canvas.drawArc(
                            mTempRectF,
                            mStartAngle.toFloat(),
                            f,
                            false,
                            mCircleRingPaint
                        )
                    }
                } else if (!mIsShowProgressOnRing) {
                    canvas.drawCircle(
                        (width / 2).toFloat(),
                        (height / 2).toFloat(),
                        (mInnerSize / 2).toFloat(),
                        mCircleRingPaint
                    )
                }
            }
            if (isSelected || isPressed || isFocused) {
                val rectF4 = mTempRectF
                val i5 = mInnerSize
                rectF4[-0.5f, -0.5f, i5 + 0.5f] = i5 + 0.5f
                mTempRectF.offset(
                    ((width - mInnerSize) / 2).toFloat(),
                    ((height - mInnerSize) / 2).toFloat()
                )
                canvas.drawArc(mTempRectF, 0.0f, 360.0f, true, mSelectorPaint)
            }
            if (mShowInnerBorder) {
                canvas.drawCircle(
                    (width / 2).toFloat(),
                    (height / 2).toFloat(),
                    (mInnerSize / 2 - mInnerStrokeWitdh / 2).toFloat(),
                    mInnerPaint
                )
            }
            if (mPulsingAnimation && mIsBuffering) {
                z = true
            }
            if (z) {
                drawBufferingPulseAnimation(canvas)
            }
            if (z) {
                j = if (API_17) {
                    SystemClock.elapsedRealtimeNanos()
                } else {
                    SystemClock.elapsedRealtime() * 1000000
                }
                mAnimationFrame = ((mLastTime - j) * 6.0E-8 + mAnimationFrame).toFloat()
                mLastTime = j
                ViewCompat.postInvalidateOnAnimation(this)
            }
            if (mIsAnimatedPlayPauseDrawable) {
                mPlayPauseDrawable?.draw(canvas)
                return
            }
            drawable = if (isPlaying || mForceDrawPause) {
                mPauseDrawable
            } else {
                mPlayDrawable
            }
            if (drawable != null) {
                drawable.bounds = mTempRect
                drawable.draw(canvas)
            }
        }
    }

    // android.view.View
    public override fun onSizeChanged(i: Int, i2: Int, i3: Int, i4: Int) {
        super.onSizeChanged(i, i2, i3, i4)
        if (!isInEditMode) {
            mPlayPauseDrawable?.setBounds(0, 0, i, i2)
        }
    }

    fun scalePlayPauseDrawable(f: Float) {
        val i = mDrawableSize
        if (i != 0) {
            mDrawableSize = (i * f).toInt()
            invalidate()
        }
    }

    fun setBackgroundImage(bitmap: Bitmap) {
        mBackgroundBitmap = getRoundedShape(bitmap)
        mBackgroundBitmapPaint.isAntiAlias = true
        mBackgroundBitmapPaint.isFilterBitmap = true
        mBackgroundBitmapPaint.isDither = true
        mBackgroundBitmapOverlayPaint.color = Color.parseColor("#99444444")
        mBackgroundBitmapOverlayPaint.isAntiAlias = true
        invalidate()
    }

    fun setButtonColorsValue(i: Int, i2: Int) {
        if (mCircleFillPaint == null) {
            val paint = Paint()
            mCircleFillPaint = paint
            paint.isAntiAlias = true
        }
        mCircleFillPaint?.color = i
        mProgressPaint.color = i2
        val parseColor = Color.parseColor("#eeeeee")
        mPlayDrawable = mPlayDrawable?.let { getColoredDrawable(it, parseColor) }
        mPauseDrawable = mPauseDrawable?.let { getColoredDrawable(it, parseColor) }
        invalidate()
    }

    fun setCircleFillAndRingColor(i: Int, i2: Int) {
        if (mCircleFillPaint == null) {
            val paint = Paint()
            mCircleFillPaint = paint
            paint.isAntiAlias = true
        }
        mCircleFillPaint?.color = i
        if (mCircleRingColor != i2) {
            mCircleRingColor = i2
            setProgressRingColor(i2)
            mCircleRingPaint.color = mCircleRingColor
            mCircleRingProgressPaint.color = adjustAlpha(
                mCircleRingColor,
                if (isWindowBackgroundDark(context)) 0.5f else 0.3f
            )
            invalidate()
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    fun setCircleFillColor(i: Int) {
        if (mCircleFillPaint == null) {
            val paint = Paint()
            mCircleFillPaint = paint
            paint.isAntiAlias = true
        }
        mCircleFillPaint?.color = i
        invalidate()
    }

    fun setCircleFillPlusRingAndPlayPauseColor(i: Int, i2: Int) {
        if (mCircleFillPaint == null) {
            val paint = Paint()
            mCircleFillPaint = paint
            paint.isAntiAlias = true
        }
        mCircleFillPaint?.color = i
        if (mCircleRingColor != i) {
            mCircleRingColor = i
            setProgressRingColor(i)
            mCircleRingPaint.color = mCircleRingColor
            mCircleRingProgressPaint.color = adjustAlpha(
                mCircleRingColor,
                if (isWindowBackgroundDark(context)) 0.5f else 0.3f
            )
        }
        mPlayPauseDrawable?.setColorFilter(i2, PorterDuff.Mode.SRC_IN)
        invalidate()
    }

    @Keep
    fun setCircleProgress(f: Float) {
        if (f != mCircleProgress) {
            mCircleProgress = f
            invalidate()
        }
    }

    fun setCircleProgressWithAnimation(f: Float, j: Long) {
        val ofFloat = ObjectAnimator.ofFloat(this, "circleProgress", f)
        mCircleProgressObjectAnimator = ofFloat
        ofFloat.duration = j
        ofFloat.interpolator = DecelerateInterpolator()
        ofFloat.start()
    }

    fun setCircleRingColor(i: Int) {
        if (mCircleRingColor != i) {
            mCircleRingColor = i
            setProgressRingColor(i)
            mCircleRingPaint.color = mCircleRingColor
            mCircleRingProgressPaint.color =
                adjustAlpha(
                    mCircleRingColor,
                    if (isWindowBackgroundDark(context)) 0.5f else 0.3f
                )
            invalidate()
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    fun setCircleRingWidth(i: Int) {
        mCircleRingWidth = i
        mCircleRingPaint.strokeWidth = i.toFloat()
        mCircleRingProgressPaint.strokeWidth = mCircleRingWidth.toFloat()
        mProgressRingPaint.strokeWidth = mCircleRingWidth.toFloat()
        ViewCompat.postInvalidateOnAnimation(this)
    }

    fun setIconSize(i: Int) {
        mDrawableSize = i
        invalidate()
    }

    fun setInnerSize(i: Int) {
        mInnerSize = i
    }

    fun setIsAnimatedPlayPauseDrawable(z: Boolean) {
        mIsAnimatedPlayPauseDrawable = z
    }

    fun setIsBuffering(z: Boolean) {
        if (mIsBuffering != z) {
            mIsBuffering = z
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    fun setIsDownloading(z: Boolean) {
        if (mIsDownloading != z) {
            mIsDownloading = z
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    fun setIsPaused(z: Boolean) {
        if (mIsPaused != z) {
            mIsPaused = z
            ViewCompat.postInvalidateOnAnimation(this)
        }
    }

    fun setPercentageTextColor(i: Int) {
        mPercentageTextPaint.color = i
    }

    fun setPlayPauseColor(i: Int) {
        mPlayPauseDrawable?.setColorFilter(i, PorterDuff.Mode.SRC_IN)
        invalidate()
    }

    fun setPlayPauseDrawable(drawable: Drawable?, drawable2: Drawable?) {
        if (drawable != null) {
            mPlayDrawable = drawable
        }
        if (drawable2 != null) {
            mPauseDrawable = drawable2
        }
        ViewCompat.postInvalidateOnAnimation(this)
    }

    fun setPlayPauseRedrawsEnabled(z: Boolean) {
        mPlayPauseRedrawsEnabled = z
    }

    fun setPlayingAndPlayed(z: Boolean, z2: Boolean, z3: Boolean) {
        val z4 = isPlaying
        if (!(z4 == z && isPlayed == z2)) {
            val z5 = z4 != z
            isPlaying = z
            if (z5) {
                val playPauseDrawable = mPlayPauseDrawable
                playPauseDrawable?.setIsPlay(z)
                val animator = mPlayPauseAnimator
                if ((animator == null || !animator.isStarted || z3) && mPlayPauseRedrawsEnabled) {
                    if (z3) {
                        animatePlayPause()
                    } else {
                        val animator2 = mPlayPauseAnimator
                        if (animator2 == null || !animator2.isStarted) {
                            if (isPlaying) {
                                playPauseDrawable?.drawPause()
                            } else {
                                playPauseDrawable?.drawPlay()
                            }
                        }
                    }
                }
            }
            isPlayed = z2
            ViewCompat.postInvalidateOnAnimation(this)
        }
        setButtonContentDescription()
    }

    fun setProgressColor(i: Int) {
        mProgressPaint.color = i
        invalidate()
    }

    fun setPulsingAnimation(z: Boolean) {
        mPulsingAnimation = z
    }

    fun setSelectorColor(i: Int) {
        mSelectorPaint.color = i
    }

    fun setSelectorColorAutoAdjust(i: Int) {
        if (!isInEditMode) {
            mSelectorPaint.color = adjustAlpha(i, 0.12f)
        }
    }

    fun setShowInnerBorder(z: Boolean) {
        mShowInnerBorder = z
        invalidate()
    }

    fun showCircleRingWithProgressOnly(i: Int) {
        mIsShowCircleRingWithProgressOnly = true
        mCircleRingProgressPaint.color = i
        invalidate()
    }

    fun showShadow(i: Int, f: Float, f2: Float, f3: Float, z: Boolean) {
        mShowCircleShadow = true
        if (z) {
            mCircleRingPaint.setShadowLayer(2.0f, 0.0f, 0.0f, i)
        }
        val paint = Paint()
        mShadowPaint = paint
        paint.style = Paint.Style.FILL
        paint.color = 0
        paint.setShadowLayer(f2, 0.0f, f3, adjustAlpha(i, f))
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    // android.view.View
    public override fun verifyDrawable(drawable: Drawable): Boolean {
        return drawable === mPlayPauseDrawable || super.verifyDrawable(drawable)
    }

    @JvmOverloads
    fun animatePlayPause(j: Long = 180L) {
        val animator = mPlayPauseAnimator
        if (animator != null) {
            animator.removeAllListeners()
            animator.end()
            animator.cancel()
        }
        val pausePlayAnimator = mPlayPauseDrawable?.pausePlayAnimator ?: return
        mPlayPauseAnimator = pausePlayAnimator
        pausePlayAnimator.interpolator = LinearInterpolator()
        pausePlayAnimator.duration = j
        pausePlayAnimator.start()
    }

    fun setCircleProgress(f: Float, z: Boolean) {
        if (z) {
            cancelCircleProgressAnimation()
        }
        if (f != mCircleProgress) {
            mCircleProgress = f
            invalidate()
        }
    }

    constructor(context: Context?, attributeSet: AttributeSet?) : super(context, attributeSet) {
        init(attributeSet)
    }

    constructor(context: Context?, attributeSet: AttributeSet?, i: Int) : super(
        context,
        attributeSet,
        i
    ) {
        init(attributeSet)
    }

    override val label: Int
        get() = if (noMedia(feedItem)) {
            R.string.mark_read_no_media_label
        } else if (isPlaying) {
            R.string.pause_label
        } else {
            R.string.play_label
        }
    override val drawable: Int
        get() = 0

    fun setFeedItem(feedItem: FeedItem) {
        this.feedItem = feedItem
    }

    private var feedItem: FeedItem? = null

    /** The playlist the row is shown in, which goes on after its episode; none for other lists. */
    var playlistId: Long = Playlist.NO_PLAYLIST

    override fun configure(button: View, icon: ImageView?, context: Activity) {
        super.configure(button, icon, context)
        if (noMedia(feedItem)) {
            setPlayPauseDrawable(
                getColoredVectorDrawable(
                    context,
                    R.drawable.ic_round_check_24,
                    accentColor(context)
                ),
                getColoredVectorDrawable(
                    context,
                    R.drawable.ic_round_check_24,
                    accentColor(context)
                )
            )
        } else {
            setPlayPauseDrawable(
                getColoredVectorDrawable(
                    context,
                    R.drawable.ic_play_48dp,
                    accentColor(context)
                ),
                getColoredVectorDrawable(
                    context,
                    R.drawable.ic_pause,
                    accentColor(context)
                )
            )
        }
    }

    override val isVisibility: Int
        get() = if (noMedia(feedItem)) {
            if (feedItem?.isPlayed == true) {
                GONE
            } else {
                VISIBLE
            }
        } else VISIBLE

    override fun onClick(context: Activity?) {
        val feedItem = this.feedItem ?: return
        if (context == null) {
            return
        }
        val media: FeedMedia? = feedItem.media

        if (media == null) {
            if (!feedItem.isPlayed()) {
                DBWriter.markItemPlayed(feedItem, FeedItem.PLAYED, true)
            }
        } else if (isPlaying) {
            if (FeedItemUtil.isCurrentlyPlaying(media)) {
                sendLocalBroadcast(context, PlaybackService.ACTION_PAUSE_PLAY_CURRENT_EPISODE)
            }
        } else {
            //this is needed for the case where the app backs up its data (with the item already downloaded) and, after restoring, the database says downloaded while the file is actually gone
            //that case is rare enough that, for stability, we just carry on
            // Only repair media that claims to be downloaded. Local folder feeds use content://
            // URIs that cannot be checked here, and never-downloaded items have nothing to fix.
            val isLocalFeed = feedItem.feed?.isLocalFeed == true
            if (media.isDownloaded && !isLocalFeed && !media.fileExists()) {
                DBTasks.notifyMissingFeedMediaFile(context, media)
            }
            if (!media.fileExists()) {
                //prompt before falling back to streaming
                UsageStatistics.logAction(UsageStatistics.ACTION_STREAM)
                if (!NetworkUtils.isStreamingAllowed()) {
                    UseStreamConfirmDialog(context, media, playlistId).show()
                    return
                }
            }

            PlaylistPlayback.onStart(playlistId, feedItem)
            PlaybackServiceStarter(context, media)
                .callEvenIfRunning(true)
                .start()
            if (VideoModeUtils.shouldShowVideo(media)) {
                context.startActivity(PlaybackService.getPlayerActivityIntent(context, media))
            }
        }
    }

    override fun getDrawableTintColor(context: Context?): Int {
        return -1
    }


    companion object {
        const val ANIMATION_PLAY_PAUSE_DURATION: Long = 180
        const val ANIMATION_PLAY_PAUSE_DURATION_ACTION_DELAY: Long = 210
        private const val API_17 = true
        const val CIRCLE_PROGRESS_BG_ALPHA_DARK_BACKGROUND = 0.5f
        const val CIRCLE_PROGRESS_BG_ALPHA_LIGHT_BACKGROUND = 0.3f
        private const val TAG = "PlayPauseProgressButton"
        fun m30854l(sb2: StringBuilder, i: Int, str: String?): String {
            sb2.append(i)
            sb2.append(str)
            return sb2.toString()
        }
    }
    
    fun setAccentDefaultTheme(){
        // a filled tonal circle with the accent glyph, like the player's tools; the ring only
        // shows where the episode has been played
        val fill = resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        setCircleFillAndRingColor(fill, accentColor(context))
        mCircleRingPaint.strokeCap = Paint.Cap.ROUND
        mTonal = true
    }
}