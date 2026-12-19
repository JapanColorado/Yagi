package dev.russell.yagi.view;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import org.greenrobot.eventbus.EventBus;

import java.util.List;

import dev.russell.yagi.common.util.LanguagesHelper;
import dev.russell.yagi.R;
import dev.russell.yagi.databinding.ViewTagsSectionBinding;
import dev.russell.yagi.discovery.EnumItuneCategory;
import dev.russell.yagi.discovery.ItunesCategoryTopLoader;
import dev.russell.yagi.event.ItunesCategoryChangeEvent;

/** The Discover categories as a row of pills (layout/view_tags_section.xml). */
public class TagsSectionView extends LinearLayout {
    private static final String TAG = "TagsSectionView";
    private ViewTagsSectionBinding binding;
    private List<EnumItuneCategory> mTags;

    /** Kept so the pending scroll can be cancelled when the view is detached. */
    private final Runnable scrollToEnd = new Runnable() {
        @Override
        public void run() {
            binding.scrollView.fullScroll(View.FOCUS_RIGHT);
        }
    };

    public TagsSectionView(Context context) {
        super(context);
        inflateContent();
    }

    /** One pill per category in a single scrolling row; the selected category is filled. */
    private void inflateTags(List<EnumItuneCategory> list) {
        if (LanguagesHelper.isCurrentLanguageRtlAndSupported(getContext())) {
            this.binding.scrollView.postDelayed(scrollToEnd, 10L);
        } else {
            this.binding.scrollView.scrollTo(0, 0);
        }
        binding.tagsContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(getContext());
        for (EnumItuneCategory category : list) {
            TextView pill = (TextView) inflater.inflate(R.layout.yagi_pager_pill, binding.tagsContainer, false);
            pill.setText(category.getStrId());
            pill.setSelected(category.getCode() == categoryCode);
            pill.setOnClickListener(v -> {
                categoryCode = category.getCode();
                for (int i = 0; i < binding.tagsContainer.getChildCount(); i++) {
                    View child = binding.tagsContainer.getChildAt(i);
                    child.setSelected(child == v);
                }
                EventBus.getDefault().post(new ItunesCategoryChangeEvent(categoryCode));
            });
            binding.tagsContainer.addView(pill);
        }
    }

    private void init() {
        if (LanguagesHelper.isCurrentLanguageRtlAndSupported(getContext())) {
            this.binding.scrollView.setLayoutDirection(LAYOUT_DIRECTION_LTR);
            this.binding.tagsContainer.setLayoutDirection(LAYOUT_DIRECTION_LTR);
            this.binding.tagsContainer.setGravity(5);
        }
    }

    private void inflateContent() {
        binding = ViewTagsSectionBinding.inflate(LayoutInflater.from(getContext()), this);
    }

    @Override // android.view.View
    public void onFinishInflate() {
        super.onFinishInflate();
        init();
    }

    @Override
    protected void onDetachedFromWindow() {
        binding.scrollView.removeCallbacks(scrollToEnd);
        super.onDetachedFromWindow();
    }

    private int categoryCode;

    public void setCurrentCode(int categoryCode) {
        this.categoryCode = categoryCode;
        setData();
    }

    public void setData() {
        this.mTags = ItunesCategoryTopLoader.enumItuneCategoryList;
        inflateTags(mTags);
    }

    public TagsSectionView(Context context, @Nullable AttributeSet attributeSet) {
        super(context, attributeSet);
        inflateContent();
    }

    public TagsSectionView(Context context, @Nullable AttributeSet attributeSet, int i) {
        super(context, attributeSet, i);
        inflateContent();
    }
}
