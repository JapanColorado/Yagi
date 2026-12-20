package dev.russell.yagi.core.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.List;

/**
 * The walk over a documents provider: a subfolder that cannot be listed leaves the result marked
 * as incomplete, so that a refresh does not delete the episodes of the files it could not see.
 */
@RunWith(RobolectricTestRunner.class)
public class LocalFolderScannerTest {

    private static final String AUTHORITY = "test.documents";
    private static final Uri TREE = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "book");

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        Robolectric.setupContentProvider(FakeDocuments.class, AUTHORITY);
    }

    @Test
    public void readableTreeIsComplete() throws Exception {
        LocalFolderScanner.Result result = LocalFolderScanner.scan(context, TREE);
        assertEquals(3, result.mediaFiles.size()); // 01, CD1/02 and Other/04
        assertFalse(result.truncated);
    }

    @Test
    public void unreadableSubfolderMarksTheResultIncomplete() throws Exception {
        LocalFolderScanner.Result result = LocalFolderScanner.scan(context,
                DocumentsContract.buildDocumentUriUsingTree(TREE, "withLocked"));
        assertEquals(1, result.mediaFiles.size());
        assertTrue("a folder that threw is missing from the result", result.truncated);
    }

    @Test
    public void subfolderWithoutCursorMarksTheResultIncomplete() throws Exception {
        LocalFolderScanner.Result result = LocalFolderScanner.scan(context,
                DocumentsContract.buildDocumentUriUsingTree(TREE, "withGone"));
        assertEquals(1, result.mediaFiles.size());
        assertTrue("a folder without a listing is missing from the result", result.truncated);
    }

    /**
     * A tiny documents tree: book/{01.mp3, CD1/{02.mp3}, Other/{04.mp3}},
     * withLocked/{03.mp3, Locked/ (throws)}, withGone/{05.mp3, Gone/ (null cursor)}.
     */
    public static class FakeDocuments extends ContentProvider {
        private static final String[] COLUMNS = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        };
        private static final String DIR = DocumentsContract.Document.MIME_TYPE_DIR;

        @Override
        public boolean onCreate() {
            return true;
        }

        @Nullable
        @Override
        public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                            @Nullable String[] selectionArgs, @Nullable String sortOrder) {
            String parent = DocumentsContract.getDocumentId(uri);
            List<Object[]> rows = new ArrayList<>();
            switch (parent) {
                case "book":
                    rows.add(file("01", "01.mp3"));
                    rows.add(new Object[]{"cd1", "CD1", DIR, null, null});
                    rows.add(new Object[]{"other", "Other", DIR, null, null});
                    break;
                case "cd1":
                    rows.add(file("02", "02.mp3"));
                    break;
                case "other":
                    rows.add(file("04", "04.mp3"));
                    break;
                case "withLocked":
                    rows.add(file("03", "03.mp3"));
                    rows.add(new Object[]{"locked", "Locked", DIR, null, null});
                    break;
                case "locked":
                    throw new SecurityException("no access");
                case "withGone":
                    rows.add(file("05", "05.mp3"));
                    rows.add(new Object[]{"gone", "Gone", DIR, null, null});
                    break;
                case "gone":
                    return null;
                default:
                    break;
            }
            MatrixCursor cursor = new MatrixCursor(COLUMNS);
            for (Object[] row : rows) {
                cursor.addRow(row);
            }
            return cursor;
        }

        private static Object[] file(String id, String name) {
            return new Object[]{id, name, "audio/mpeg", 1L, 0L};
        }

        @Nullable
        @Override
        public String getType(@NonNull Uri uri) {
            return null;
        }

        @Nullable
        @Override
        public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
            return null;
        }

        @Override
        public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
            return 0;
        }

        @Override
        public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
                          @Nullable String[] selectionArgs) {
            return 0;
        }
    }
}
