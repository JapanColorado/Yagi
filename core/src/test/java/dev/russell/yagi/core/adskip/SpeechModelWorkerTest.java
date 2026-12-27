package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;
import androidx.work.Configuration;
import androidx.work.NetworkType;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import org.apache.commons.io.FileUtils;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.IOException;
import java.util.List;

import dev.russell.yagi.core.pref.Prefs;

/** What becomes of the speech model of the previous version when the app is updated. */
@RunWith(RobolectricTestRunner.class)
public class SpeechModelWorkerTest {

    private Context context;
    private File root;
    private File oldModel;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        Prefs.init(context);
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, new Configuration.Builder().build());
        }
        root = new File(context.getNoBackupFilesDir(), "speech");
        oldModel = new File(root, "vosk-model-small-en-us-0.15");
    }

    private void haveOldModel() throws IOException {
        FileUtils.writeStringToFile(new File(oldModel, "am/final.mdl"), "old", "UTF-8");
        FileUtils.writeStringToFile(new File(oldModel, ".installed"), "", "UTF-8");
    }

    private List<WorkInfo> queued() throws Exception {
        return WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(SpeechModelWorker.WORK_NAME).get();
    }

    @Test
    public void theOldModelIsReplacedOnTheNextWifi() throws Exception {
        haveOldModel();
        SpeechModelWorker.replaceOldModel(context);
        assertFalse(oldModel.exists());
        assertTrue(Prefs.isAdSkipOnDeviceTranscripts());
        assertEquals(1, queued().size());
        assertEquals(NetworkType.UNMETERED,
                queued().get(0).getConstraints().getRequiredNetworkType());
    }

    @Test
    public void whoSwitchedTranscriptionOffStaysOff() throws Exception {
        haveOldModel();
        Prefs.setAdSkipOnDeviceTranscripts(false);
        SpeechModelWorker.replaceOldModel(context);
        assertFalse(oldModel.exists());
        assertFalse(Prefs.isAdSkipOnDeviceTranscripts());
        assertTrue(queued().isEmpty());
    }

    @Test
    public void withoutAnOldModelNothingIsFetchedAhead() throws Exception {
        SpeechModelWorker.replaceOldModel(context);
        assertTrue(queued().isEmpty());
        assertFalse(root.exists());
    }
}
