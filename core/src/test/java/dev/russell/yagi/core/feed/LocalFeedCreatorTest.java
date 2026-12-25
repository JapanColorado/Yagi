package dev.russell.yagi.core.feed;

import android.app.Application;
import android.net.Uri;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.pref.UsageStatistics;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.core.sync.SynchronizationCredentials;
import dev.russell.yagi.core.sync.SynchronizationSettings;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.SortOrder;
import dev.russell.yagi.storage.db.Db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** A picked folder becomes one feed, and only once. */
@RunWith(RobolectricTestRunner.class)
public class LocalFeedCreatorTest {

    private static final String TREE = "content://com.example.documents/tree/primary%3AShows";

    private Application context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit();
        Prefs.resetForTests();
        Prefs.init(context);
        PlaybackPreferences.init(context);
        UsageStatistics.init(context);
        SynchronizationCredentials.init(context);
        SynchronizationSettings.init(context);
        Db.init(context);
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    @Test
    public void aFolderBecomesOneSubscribedFeedInTrackOrder() {
        Feed added = LocalFeedCreator.addLocalFolder(context, Uri.parse(TREE));

        assertEquals(1, DBReader.getFeedList().size());
        Feed stored = DBReader.getFeed(added.getId());
        assertEquals(Feed.PREFIX_LOCAL_FOLDER + TREE, stored.getDownload_url());
        assertEquals(SortOrder.TRACK_ORDER, stored.getSortOrder());
        assertTrue(stored.isSubscribed());
    }

    @Test
    public void pickingTheSameFolderAgainReturnsItsFeed() {
        Feed first = LocalFeedCreator.addLocalFolder(context, Uri.parse(TREE));
        Feed second = LocalFeedCreator.addLocalFolder(context, Uri.parse(TREE));

        assertEquals(first.getId(), second.getId());
        assertEquals(1, DBReader.getFeedList().size());
    }

    /** Earlier versions made one feed per book folder inside a picked tree. */
    @Test
    public void aFolderThatAlreadyHasAFeedFromInsideAnotherTreeIsNotAddedTwice() throws Exception {
        Feed inside = new Feed(Feed.PREFIX_LOCAL_FOLDER + TREE + "/document/primary%3AShows%2FOne", null, "One");
        inside.setSubscribed(true);
        inside.setItems(new ArrayList<>());
        DBWriter.addNewFeed(context, inside).get();

        Feed picked = LocalFeedCreator.addLocalFolder(context,
                Uri.parse("content://com.example.documents/tree/primary%3AShows%2FOne"));

        assertEquals(inside.getId(), picked.getId());
        assertEquals(1, DBReader.getFeedList().size());
    }
}
