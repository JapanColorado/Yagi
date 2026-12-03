package dev.russell.yagi.core.feed;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class LocalLibraryStoreTest {

    @Test
    public void anUnreadableFolderDoesNotHideTheOnesAfterIt() {
        Context context = ApplicationProvider.getApplicationContext();
        // the middle entry has no "uri"
        context.getSharedPreferences("local_libraries", Context.MODE_PRIVATE).edit()
                .putString("libraries", "[{\"uri\":\"content://a\",\"name\":\"A\"},"
                        + "{\"name\":\"broken\"},"
                        + "{\"uri\":\"content://c\",\"name\":\"C\",\"known\":[\"one\"]}]")
                .commit();

        List<LocalLibraryStore.Library> libraries = LocalLibraryStore.getAll(context);

        assertEquals(2, libraries.size());
        assertEquals("content://a", libraries.get(0).treeUri);
        assertEquals("content://c", libraries.get(1).treeUri);
        assertEquals(1, libraries.get(1).knownParts.size());
    }
}
