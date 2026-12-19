package dev.russell.yagi.fragment;

import static android.content.Context.MODE_PRIVATE;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;


import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import dev.russell.yagi.common.util.DoubleClickBackToContentTopListener;
import dev.russell.yagi.common.util.Timber;
import dev.russell.yagi.MyApp;
import dev.russell.yagi.R;
import dev.russell.yagi.activity.MainActivity;
import dev.russell.yagi.adapter.ItunesAdapter;
import dev.russell.yagi.adapter.PlaceholderRowsAdapter;
import dev.russell.yagi.adapter.StaticViewAdapter;
import dev.russell.yagi.dialog.AddFeedByUrlDialog;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.databinding.DiscoverLayoutBinding;
import dev.russell.yagi.discovery.CombinedSearcher;
import dev.russell.yagi.discovery.ItunesCategoryTopLoader;
import dev.russell.yagi.discovery.PodcastSearchResult;
import dev.russell.yagi.event.FeedListUpdateEvent;
import dev.russell.yagi.event.ItunesCategoryChangeEvent;
import dev.russell.yagi.common.common.prefs.supportv7.dialogs.PreferenceListDialog;
import dev.russell.yagi.util.LocalFeedImporter;
import dev.russell.yagi.util.OpmlImportLauncher;
import dev.russell.yagi.view.TagsSectionView;
import dev.russell.yagi.theme.util.scroll.ThemedFastScroller;
import io.reactivex.Observable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

/**
 * Discover: a search field, tiles that add a podcast by URL, from the device or from an OPML file,
 * the categories as pills and the top podcasts of the chosen category and country.
 */
public class DiscoverFragment extends Fragment implements Toolbar.OnMenuItemClickListener , DoubleClickBackToContentTopListener.IBackToContentTopView{

    public static final String TAG = "DiscoverFragment";
    private static final String KEY_UP_ARROW = "up_arrow";

    private DiscoverLayoutBinding viewBinding;
    private MainActivity activity;
    private boolean displayUpArrow;

    private SharedPreferences prefs;

    /**
     * Adapter responsible with the search results.
     */
    private ItunesAdapter adapter;
    private RecyclerView gridView;
    private TextView txtvError;
    private Button butRetry;
    private TextView txtvEmpty;
    private ConcatAdapter concatAdapter;
    private final PlaceholderRowsAdapter placeholders =
            new PlaceholderRowsAdapter(8, R.layout.item_small_recyclerview_skeleton);
    private final OpmlImportLauncher opmlImportLauncher = new OpmlImportLauncher(this);
    private final LocalFeedImporter localFeedImporter = new LocalFeedImporter(this);

    /**
     * List of podcasts retreived from the search.
     */
    private List<PodcastSearchResult> topList;
    private Disposable disposable;
    private String countryCode = "US";
    private int categoryCode;

    /**
     * Replace adapter data with provided search results from SearchTask.
     *
     * @param result List of Podcast objects containing search results
     */
    private void updateData(List<PodcastSearchResult> result) {
        showPlaceholders(false);
        txtvEmpty.setVisibility(result != null && result.size() > 0 ? View.GONE : View.VISIBLE);
        adapter.addAll(result);
    }

    /** While the top list loads, placeholder rows stand in for it under the header. */
    private void showPlaceholders(boolean show) {
        boolean shown = concatAdapter.getAdapters().contains(placeholders);
        if (show && !shown) {
            concatAdapter.addAdapter(placeholders);
        } else if (!show && shown) {
            concatAdapter.removeAdapter(placeholders);
        }
    }



    @Override
    @Nullable
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        super.onCreateView(inflater, container, savedInstanceState);
        viewBinding = DiscoverLayoutBinding.inflate(getLayoutInflater());
        activity = (MainActivity) getActivity();

        Toolbar toolbar = viewBinding.appBarLayout.getToolbar();
        toolbar.setOnMenuItemClickListener(this);
        toolbar.setTitle(R.string.discover);
        displayUpArrow = getParentFragmentManager().getBackStackEntryCount() != 0;
        if (savedInstanceState != null) {
            displayUpArrow = savedInstanceState.getBoolean(KEY_UP_ARROW);
        }
        ((MainActivity) getActivity()).setupToolbarToggle(toolbar, displayUpArrow);
        toolbar.inflateMenu(R.menu.discover);

        gridView = viewBinding.gridView;
        gridView.setLayoutManager(new LinearLayoutManager(getContext()));
        adapter = new ItunesAdapter(getActivity(), new ArrayList<>(), true, false);
        View header = inflater.inflate(R.layout.discover_header, gridView, false);
        concatAdapter = new ConcatAdapter(new StaticViewAdapter(header), adapter);
        gridView.setAdapter(concatAdapter);
        toolbar.setOnClickListener(new DoubleClickBackToContentTopListener(this));

        header.findViewById(R.id.discoverSearchField).setOnClickListener(v -> performSearch());
        header.findViewById(R.id.discoverAddByUrl).setOnClickListener(
                v -> AddFeedByUrlDialog.show(requireContext()));
        header.findViewById(R.id.discoverAddFromDevice).setOnClickListener(
                v -> localFeedImporter.addFromDevice());
        header.findViewById(R.id.discoverImportOpml).setOnClickListener(
                v -> opmlImportLauncher.launch());

        txtvError = header.findViewById(R.id.txtvError);
        butRetry = header.findViewById(R.id.butRetry);
        txtvEmpty = header.findViewById(R.id.discoverEmpty);

        TagsSectionView tagsSectionView = header.findViewById(R.id.tags_view);
        tagsSectionView.setCurrentCode(categoryCode);

        ThemedFastScroller.create(gridView);

        getSubedFeedsList();

        loadToplist(countryCode);
        return viewBinding.getRoot();
    }

    private Disposable getFeedsListDisposable;

    private void getSubedFeedsList() {
        if (getFeedsListDisposable != null) {
            // an older, slower load must not overwrite the newer list of subscriptions
            getFeedsListDisposable.dispose();
        }
        getFeedsListDisposable = Observable.fromCallable(DBReader::getFeedList)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        feeds -> {
                            adapter.setSubscribedFeeds(feeds);
                            //download finished, the feed is now in the database
                        }, error -> Log.e(TAG, Log.getStackTraceString(error))
                );
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        outState.putBoolean(KEY_UP_ARROW, displayUpArrow);
        super.onSaveInstanceState(outState);
    }

    @Override
    public boolean onMenuItemClick(MenuItem item) {
        final int itemId = item.getItemId();
        if (itemId == R.id.switch_country) {
            showSwitchCountryDialog();
            return true;
        } else if (itemId == R.id.search) {
            performSearch();
            return true;
        }
        return false;
    }


    private void performSearch() {
        String query = "";

        activity.loadChildFragment(OnlineSearchFragment.newInstance(CombinedSearcher.class, query));
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        //keeping this makes adding files from OPML fail after switching to dark mode; unclear whether commenting it out causes other problems, the git history says little about it
//        setRetainInstance(true);
        prefs = getActivity().getSharedPreferences(ItunesCategoryTopLoader.PREFS, MODE_PRIVATE);
        countryCode = prefs.getString(ItunesCategoryTopLoader.PREF_KEY_COUNTRY_CODE, Locale.getDefault().getCountry());
        categoryCode = prefs.getInt(ItunesCategoryTopLoader.PREF_KEY_CATEGORY_CODE, 0);
    }

    private void loadToplist(String country) {
        if (disposable != null) {
            disposable.dispose();
        }

        adapter.addAll(new ArrayList<>());
        showPlaceholders(true);
        txtvError.setVisibility(View.GONE);
        butRetry.setVisibility(View.GONE);
        txtvEmpty.setVisibility(View.GONE);

        ItunesCategoryTopLoader loader = new ItunesCategoryTopLoader(getContext());
        disposable = loader.loadToplist(country, 100, categoryCode).subscribe(
                podcasts -> {
                    topList = podcasts;
                    updateData(topList);
                }, error -> {
                    Log.e(TAG, Log.getStackTraceString(error));
                    showPlaceholders(false);
                    if (error instanceof SocketTimeoutException
                            || error instanceof UnknownHostException) {
                        txtvError.setText(R.string.download_error_connection_error);
                    } else {
                        txtvError.setText(error.getMessage());
                    }
                    txtvError.setVisibility(View.VISIBLE);
                    butRetry.setOnClickListener(v -> loadToplist(country));
                    butRetry.setVisibility(View.VISIBLE);
                });
    }

    public void showSwitchCountryDialog() {

        List<String> countryCodeArray = new ArrayList<String>(Arrays.asList(Locale.getISOCountries()));
        HashMap<String, String> countryCodeNames = new HashMap<String, String>();
        for (String code : countryCodeArray) {
            Locale locale = new Locale("", code);
            String countryName = locale.getDisplayCountry();
            if (countryName != null) {
                countryCodeNames.put(code, countryName);
            }
        }

        List<String> countryNamesSort = new ArrayList<String>(countryCodeNames.values());
        Collections.sort(countryNamesSort);

        final String[] countryList = (String[]) countryNamesSort.toArray(new String[]{});

        PreferenceListDialog preferenceListDialog = new PreferenceListDialog(getContext(),
                getString(R.string.pref_language_name));

        preferenceListDialog.setSelection(countryNamesSort.indexOf(countryCodeNames.get(countryCode)));

        preferenceListDialog.openDialog(countryList);
        preferenceListDialog.setOnPreferenceChangedListener(which -> {
            String countryName = countryList[which];

            for (Object o : countryCodeNames.keySet()) {
                if (countryCodeNames.get(o).equals(countryName)) {
                    countryCode = o.toString();
                    break;
                }
            }

            prefs.edit()
                    .putString(ItunesCategoryTopLoader.PREF_KEY_COUNTRY_CODE, countryCode)
                    .apply();

            loadToplist(countryCode);

        });
    }

    @Override
    public void backToContentTop() {
        gridView.scrollToPosition(5);
        gridView.post(() -> gridView.smoothScrollToPosition(0));
    }


    @Override
    public void onDestroy() {
        super.onDestroy();
        localFeedImporter.dispose();
        if (disposable != null) {
            disposable.dispose();
        }

        if (getFeedsListDisposable != null) {
            getFeedsListDisposable.dispose();
        }
    }


    @Subscribe(threadMode = ThreadMode.MAIN)
    public void changeItunesCategory(ItunesCategoryChangeEvent itunesCategoryChangeEvent) {
        categoryCode = itunesCategoryChangeEvent.getCode();
        prefs.edit().putInt(ItunesCategoryTopLoader.PREF_KEY_CATEGORY_CODE, categoryCode).apply();
        loadToplist(countryCode);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onFeedListChanged(FeedListUpdateEvent event) {
        //subscription state changed
        getSubedFeedsList();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        EventBus.getDefault().register(this);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        EventBus.getDefault().unregister(this);
    }
}
