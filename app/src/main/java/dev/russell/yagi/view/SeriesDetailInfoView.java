package dev.russell.yagi.view;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.text.Html;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ClickableSpan;
import android.text.Selection;
import android.text.util.Linkify;
import android.util.AttributeSet;
import android.util.Patterns;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import dev.russell.yagi.R;
import dev.russell.yagi.common.util.TopSnackbarUtil;
import dev.russell.yagi.core.util.BookmarkUtils;
import dev.russell.yagi.core.util.Converter;
import dev.russell.yagi.databinding.ViewSeriesDetailInfoBinding;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFunding;
import dev.russell.yagi.model.feed.Person;
import dev.russell.yagi.model.feed.Soundbite;
import dev.russell.yagi.util.MovementCheck;

/**
 * What a podcast is about, in the header of its page: collapsed, the first lines of the
 * description; expanded, the whole description with its links, the website and feed addresses
 * (each with a copy button), the funding links and the hosts. A tap on the description switches
 * between the two; the page's "About" tile does the same through {@link #setExpanded}. A skeleton
 * stands in until both the podcast and its episodes have loaded.
 */
public class SeriesDetailInfoView extends FrameLayout {
    private static final int COLLAPSED_LINES = 4;

    private ViewSeriesDetailInfoBinding binding;
    @Nullable
    private String description;
    private boolean episodesLoaded;
    private boolean infoLoaded;
    private boolean expanded;
    @Nullable
    private FragmentActivity activity;
    @Nullable
    private Runnable onExpandedChanged;

    public SeriesDetailInfoView(@NonNull Context context) {
        super(context);
        inflateContent();
    }

    public SeriesDetailInfoView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        inflateContent();
    }

    public SeriesDetailInfoView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        inflateContent();
    }

    public SeriesDetailInfoView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        inflateContent();
    }

    private void inflateContent() {
        binding = ViewSeriesDetailInfoBinding.inflate(LayoutInflater.from(getContext()), this);
        binding.description.setOnClickListener(v -> {
            if (expanded && isLinkTapped()) {
                return; // the link opens; the description stays as it is
            }
            setExpanded(!expanded);
        });
        binding.txtvFeedUrl.setMovementMethod(MovementCheck.getInstance());
        binding.txtvPodcastUrl.setMovementMethod(MovementCheck.getInstance());
        binding.txtvFundingUrl.setMovementMethod(MovementCheck.getInstance());
    }

    /**
     * Whether the tap that is being handled was on a link: the link movement method selects the
     * link under the finger, and clears the selection for a tap anywhere else.
     */
    private boolean isLinkTapped() {
        CharSequence text = binding.description.getText();
        if (!(text instanceof Spanned)) {
            return false;
        }
        int start = Selection.getSelectionStart(text);
        int end = Selection.getSelectionEnd(text);
        return start >= 0 && end > start
                && ((Spanned) text).getSpans(start, end, ClickableSpan.class).length > 0;
    }

    /** True once both the podcast and its episodes have loaded. */
    public boolean isAllDataLoaded() {
        return infoLoaded && episodesLoaded;
    }

    public boolean isExpanded() {
        return expanded;
    }

    /** Runs after {@link #setExpanded} changed what is shown (also after a tap on the description). */
    public void setOnExpandedChangedListener(@Nullable Runnable listener) {
        onExpandedChanged = listener;
    }

    public void setEpisodesLoaded(boolean loaded) {
        if (loaded != episodesLoaded) {
            episodesLoaded = loaded;
            updateLoadedState();
        }
    }

    public void setData(@NonNull Feed feed, @NonNull FragmentActivity fragmentActivity) {
        activity = fragmentActivity;
        description = null;
        if (!TextUtils.isEmpty(feed.getDescription())) {
            Spanned fromHtml = Html.fromHtml(feed.getDescription());
            description = fromHtml.toString().trim();
        }

        String link = feed.getLink();
        boolean hasLink = !TextUtils.isEmpty(link) && Patterns.WEB_URL.matcher(link).matches();
        binding.podcastUrlL.setVisibility(hasLink ? View.VISIBLE : View.GONE);
        binding.txtvPodcastUrl.setText(link);
        binding.copyPodcastUrlItem.setOnClickListener(new CopyListener(link));

        String feedUrl = feed.getDownload_url();
        boolean hasFeedUrl = !TextUtils.isEmpty(feedUrl) && Patterns.WEB_URL.matcher(feedUrl).matches();
        binding.feedUrlL.setVisibility(hasFeedUrl ? View.VISIBLE : View.GONE);
        binding.txtvFeedUrl.setText(feedUrl);
        binding.copyFeedUrlItem.setOnClickListener(new CopyListener(feedUrl));

        bindFunding(feed);
        bindHosts(feed);

        infoLoaded = true;
        updateLoadedState();
        showDescription();
    }

    private void bindFunding(Feed feed) {
        ArrayList<FeedFunding> fundingList = feed.getPaymentLinks();
        if (fundingList == null || fundingList.isEmpty()) {
            binding.lblSupport.setVisibility(View.GONE);
            binding.txtvFundingUrl.setVisibility(View.GONE);
            return;
        }
        StringBuilder str = new StringBuilder();
        HashSet<String> seen = new HashSet<>();
        // When several funding tags point at the same URL, only the first is shown.
        for (FeedFunding funding : fundingList) {
            if (seen.contains(funding.url)) {
                continue;
            }
            seen.add(funding.url);
            str.append(funding.content.isEmpty()
                    ? getContext().getResources().getString(R.string.support_podcast)
                    : funding.content).append(" - ").append(funding.url);
            str.append("\n");
        }
        binding.txtvFundingUrl.setText(StringUtils.trim(str.toString()));
        binding.lblSupport.setVisibility(View.VISIBLE);
        binding.txtvFundingUrl.setVisibility(View.VISIBLE);
    }

    /** The podcast's hosts and co-hosts from its channel-level {@code <podcast:person>} tags. */
    private void bindHosts(Feed feed) {
        List<Person> hosts = new ArrayList<>();
        if (feed.getPersons() != null) {
            for (Person person : feed.getPersons()) {
                if (person.isHost()) {
                    hosts.add(person);
                }
            }
        }
        int visibility = hosts.isEmpty() ? View.GONE : View.VISIBLE;
        binding.lblHosts.setVisibility(visibility);
        binding.hostsScroll.setVisibility(visibility);
        PodcastingViews.bindPeople(binding.hostsRow, hosts);
    }

    /**
     * Shows the "Play a highlight" button for {@code soundbite}, or hides it when null.
     * {@code onPlay} runs when it is tapped.
     */
    public void setHighlight(@Nullable Soundbite soundbite, @Nullable Runnable onPlay) {
        if (soundbite == null || onPlay == null) {
            binding.playHighlightButton.setVisibility(View.GONE);
            binding.playHighlightButton.setOnClickListener(null);
            return;
        }
        String title = PodcastingViews.highlightTitle(getContext(), soundbite);
        binding.playHighlightButton.setContentDescription(getContext().getString(
                R.string.highlight_play_description, title,
                BookmarkUtils.formatPosition(soundbite.getStartMs()),
                Converter.getDurationStringLocalized(
                        getContext(), soundbite.getDurationMs())));
        binding.playHighlightButton.setOnClickListener(v -> onPlay.run());
        binding.playHighlightButton.setVisibility(View.VISIBLE);
    }

    /** Expanded: the whole description with working links, and the links, funding and hosts. */
    public void setExpanded(boolean expand) {
        expanded = expand;
        showDescription();
        if (onExpandedChanged != null) {
            onExpandedChanged.run();
        }
    }

    private void updateLoadedState() {
        boolean loaded = isAllDataLoaded();
        binding.contentPlaceholder.setVisibility(loaded ? View.GONE : View.VISIBLE);
        if (loaded) {
            binding.contentPlaceholder.showOriginal();
        } else {
            binding.contentPlaceholder.showSkeleton();
        }
        showDescription();
    }

    private void showDescription() {
        boolean loaded = isAllDataLoaded();
        binding.linksContainer.setVisibility(loaded && expanded ? View.VISIBLE : View.GONE);
        if (!loaded || TextUtils.isEmpty(description)) {
            binding.description.setVisibility(View.GONE);
            return;
        }
        binding.description.setMaxLines(expanded ? Integer.MAX_VALUE : COLLAPSED_LINES);
        binding.description.setMovementMethod(expanded ? MovementCheck.getInstance() : null);
        binding.description.setAutoLinkMask(expanded ? Linkify.WEB_URLS : 0);
        // set again so the link mask applies
        binding.description.setText(description);
        binding.description.setVisibility(View.VISIBLE);
    }

    private class CopyListener implements View.OnClickListener {
        @Nullable
        private final String copyStr;

        CopyListener(@Nullable String str) {
            copyStr = str;
        }

        @Override
        public void onClick(View v) {
            if (copyStr == null) {
                return;
            }
            ClipboardManager cm = ContextCompat.getSystemService(getContext(), ClipboardManager.class);
            if (cm == null) {
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText(copyStr, copyStr));
            if (Build.VERSION.SDK_INT <= 32 && activity != null) {
                TopSnackbarUtil.showSnack(activity, R.string.copied_to_clipboard, Toast.LENGTH_SHORT);
            }
        }
    }
}
