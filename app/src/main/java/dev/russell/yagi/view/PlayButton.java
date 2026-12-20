package dev.russell.yagi.view;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat;

import dev.russell.yagi.common.util.Timber;
import dev.russell.yagi.R;
import dev.russell.yagi.activity.LockScreenActivity;

public class PlayButton extends AppCompatImageButton {
    /** Null until the first state arrives, so that one is always applied whatever the layout drew. */
    @Nullable
    private Boolean isShowPlay = null;
    private boolean isVideoScreen = false;

    public PlayButton(@NonNull Context context) {
        super(context);
    }

    public PlayButton(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public PlayButton(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setIsVideoScreen(boolean isVideoScreen) {
        this.isVideoScreen = isVideoScreen;
    }

    public void setIsShowPlay(boolean showPlay) {
        Context context = getContext();
        if (this.isShowPlay == null || this.isShowPlay != showPlay) {
            boolean first = this.isShowPlay == null;
            this.isShowPlay = showPlay;
            setContentDescription(getContext().getString(showPlay ? R.string.play_label : R.string.pause_label));
            if (first && showPlay && !isVideoScreen) {
                return; // the layouts already draw the play icon, tinted for their screen
            }
            if (isVideoScreen) {
                setImageResource(showPlay ? R.drawable.ic_play_video_white : R.drawable.ic_pause_video_white);
            } else if (!getGlobalVisibleRect(new Rect()) || context instanceof LockScreenActivity) {
                //isShown() is useless for off-screen views, and tinting the icon makes it render wrong once the animation finishes (reproducible when switching the adapter app color); the lock screen cannot avoid this either, since it really is visible when this runs
                Timber.v("showPlay" + showPlay);
                setImageResource(showPlay ? R.drawable.ic_play_48dp : R.drawable.ic_pause);
            } else if (showPlay) {
                Timber.v("showPlayDrawbale to play");
                AnimatedVectorDrawableCompat drawable = AnimatedVectorDrawableCompat.create(
                        getContext(), R.drawable.ic_animate_pause_play);
                setImageDrawable(drawable);
                drawable.start();
            } else {
                Timber.v("showPlayDrawbale to pause");
                AnimatedVectorDrawableCompat drawable = AnimatedVectorDrawableCompat.create(
                        getContext(), R.drawable.ic_animate_play_pause);
                setImageDrawable(drawable);
                drawable.start();
            }
        }
    }
}
