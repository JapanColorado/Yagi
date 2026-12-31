package dev.russell.yagi.fragment.pref;

import android.content.res.Resources;

import androidx.annotation.NonNull;
import androidx.preference.ListPreference;

import dev.russell.yagi.R;
import dev.russell.yagi.model.playback.VolumeLeveling;

/**
 * Shared bits of the two Volume leveling list preferences (global default and per podcast), like
 * {@link ClearVoicePreferences}: the entries name the modes (Off / Gentle / Strong) and the
 * summary is the selected one.
 */
public final class VolumeLevelingPreferences {
    private VolumeLevelingPreferences() {
    }

    /** Shows {@code mode} as the preference's value in the summary too. */
    static void show(@NonNull ListPreference preference, int mode) {
        int sanitized = VolumeLeveling.sanitize(mode);
        preference.setValue(String.valueOf(sanitized));
        updateSummary(preference, sanitized);
    }

    static void updateSummary(@NonNull ListPreference preference, int mode) {
        Resources res = preference.getContext().getResources();
        String[] names = res.getStringArray(R.array.volume_leveling_options);
        preference.setSummary(names[Math.min(VolumeLeveling.sanitize(mode), names.length - 1)]);
    }

    /** The mode a ListPreference change listener received, or -1 if it is not one. */
    static int parse(Object newValue) {
        if (!(newValue instanceof String)) {
            return -1;
        }
        try {
            return VolumeLeveling.sanitize(Integer.parseInt((String) newValue));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
