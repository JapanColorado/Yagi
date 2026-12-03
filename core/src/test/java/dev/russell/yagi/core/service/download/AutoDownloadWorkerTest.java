package dev.russell.yagi.core.service.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.work.Constraints;
import androidx.work.NetworkType;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class AutoDownloadWorkerTest {

    @Test
    public void waitsForWifiAndTheChargerByDefault() {
        Constraints constraints = AutoDownloadWorker.constraintsFor(false, false);
        assertEquals(NetworkType.UNMETERED, constraints.getRequiredNetworkType());
        assertTrue(constraints.requiresCharging());
    }

    @Test
    public void followsTheMobileAndBatterySettings() {
        Constraints constraints = AutoDownloadWorker.constraintsFor(true, true);
        assertEquals(NetworkType.CONNECTED, constraints.getRequiredNetworkType());
        assertFalse(constraints.requiresCharging());
    }
}
