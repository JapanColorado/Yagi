package dev.russell.yagi.fragment.pref;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.Toast;

import androidx.annotation.ArrayRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.collection.ArrayMap;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import androidx.preference.TwoStatePreference;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import org.greenrobot.eventbus.EventBus;

import java.util.List;
import java.util.Map;

import dev.russell.yagi.R;
import dev.russell.yagi.activity.SettingsActivity;
import dev.russell.yagi.common.util.TopSnackbarUtil;
import dev.russell.yagi.common.views.AccentMaterialDialog;
import dev.russell.yagi.core.adskip.ClaudeAdClient;
import dev.russell.yagi.core.adskip.ClaudeException;
import dev.russell.yagi.core.adskip.SpeechModel;
import dev.russell.yagi.core.adskip.SpeechModelWorker;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.service.download.PodcastHttpClient;
import dev.russell.yagi.databinding.ClaudeApiKeyDialogBinding;
import dev.russell.yagi.event.settings.AdSkipChangedEvent;
import io.reactivex.Completable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

/**
 * The global ad-skip defaults. Each podcast can override "Detect ads" in its own settings, so
 * the other options here matter even while the global switch is off.
 */
public class AdSkipPrefFragment extends AbsSettingsFragment
        implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = "AdSkipPrefFragment";

    /** The Claude API key entry; not persisted itself, the key is kept by {@link Prefs}. */
    private static final String PREF_CLAUDE_KEY = "pref_ad_skip_claude_key";

    @Nullable
    private AlertDialog claudeKeyDialog;
    @Nullable
    private Disposable claudeKeyCheck;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.pref_ad_skip);
        showChoiceInSummary(Prefs.PREF_AD_SKIP_SENSITIVITY, R.array.ad_skip_sensitivity_values,
                R.array.ad_skip_sensitivity_options, R.string.pref_ad_skip_sensitivity_sum);
        // Read by the player every second, so a change needs no event.
        showChoiceInSummary(Prefs.PREF_AD_SKIP_DELAY_SECS, R.array.ad_skip_delay_values,
                R.array.ad_skip_delay_options, R.string.pref_ad_skip_delay_sum);
        Preference claudeKey = findPreference(PREF_CLAUDE_KEY);
        if (claudeKey != null) {
            claudeKey.setOnPreferenceClickListener(preference -> {
                showClaudeKeyDialog();
                return true;
            });
        }
        updateClaudeKeySummary();
        setUpOnDeviceTranscripts();
    }

    /**
     * Switching on-device transcription on downloads the speech model (the summary follows the
     * download); switching it off removes the model again.
     */
    @SuppressLint("CheckResult") // fire-and-forget: app-scoped file removal with its own onError; must outlive the screen
    private void setUpOnDeviceTranscripts() {
        TwoStatePreference pref = findPreference(Prefs.PREF_AD_SKIP_ON_DEVICE_TRANSCRIPTS);
        if (pref == null) {
            return;
        }
        pref.setOnPreferenceChangeListener((preference, newValue) -> {
            if (Boolean.TRUE.equals(newValue)) {
                SpeechModelWorker.enqueue(requireContext().getApplicationContext());
            } else {
                Context context = requireContext().getApplicationContext();
                Completable.fromAction(() -> SpeechModelWorker.cancelAndDelete(context))
                        .subscribeOn(Schedulers.io())
                        .subscribe(() -> { },
                                error -> Log.e(TAG, "Could not remove the speech model", error));
            }
            return true;
        });
        Context context = requireContext().getApplicationContext();
        if (pref.isChecked() && !SpeechModel.isInstalled(context)) {
            // On (the default) but not downloaded yet: fetch it on the next Wi-Fi.
            SpeechModelWorker.enqueueOnWifi(context);
        }
        WorkManager.getInstance(context)
                .getWorkInfosForUniqueWorkLiveData(SpeechModelWorker.WORK_NAME)
                .observe(this, infos -> updateOnDeviceSummary(pref, infos));
    }

    private void updateOnDeviceSummary(@NonNull TwoStatePreference pref,
                                       @Nullable List<WorkInfo> infos) {
        WorkInfo info = infos == null || infos.isEmpty() ? null : infos.get(infos.size() - 1);
        boolean installed = SpeechModel.isInstalled(requireContext());
        if (info != null && info.getState() == WorkInfo.State.RUNNING) {
            float progress = info.getProgress().getFloat(SpeechModelWorker.KEY_PROGRESS, 0f);
            pref.setSummary(getString(R.string.pref_ad_skip_on_device_downloading,
                    Math.round(progress * 100)));
        } else if (info != null && (info.getState() == WorkInfo.State.ENQUEUED
                || info.getState() == WorkInfo.State.BLOCKED)) {
            pref.setSummary(R.string.pref_ad_skip_on_device_waiting);
        } else if (info != null && info.getState() == WorkInfo.State.FAILED && !installed) {
            pref.setChecked(false);
            pref.setSummary(R.string.pref_ad_skip_on_device_failed);
        } else if (pref.isChecked() && installed) {
            pref.setSummary(R.string.pref_ad_skip_on_device_ready);
        } else {
            pref.setSummary(R.string.pref_ad_skip_on_device_sum);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        ((SettingsActivity) getActivity()).setTitle(R.string.pref_ad_skip_category);
        PreferenceManager.getDefaultSharedPreferences(getContext()).registerOnSharedPreferenceChangeListener(this);
    }

    @Override
    public void onStop() {
        super.onStop();
        PreferenceManager.getDefaultSharedPreferences(getContext()).unregisterOnSharedPreferenceChangeListener(this);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        // The check keeps running while the screen is only in the background, so a key typed
        // before switching apps is still checked and saved; it ends with the screen.
        if (claudeKeyCheck != null) {
            claudeKeyCheck.dispose();
            claudeKeyCheck = null;
        }
        if (claudeKeyDialog != null) {
            claudeKeyDialog.dismiss();
            claudeKeyDialog = null;
        }
    }

    private void updateClaudeKeySummary() {
        Preference pref = findPreference(PREF_CLAUDE_KEY);
        if (pref != null) {
            pref.setSummary(Prefs.hasClaudeApiKey()
                    ? R.string.pref_ad_skip_claude_key_sum_set
                    : R.string.pref_ad_skip_claude_key_sum_unset);
        }
    }

    /**
     * Asks for the Anthropic API key. Save checks the key with Anthropic first: a key Anthropic
     * rejects is not saved and stays in the field to be corrected, while a check that cannot be
     * made (offline, Anthropic unreachable) saves the key anyway and says so. An empty field
     * saved over an existing key removes it, like Remove.
     */
    private void showClaudeKeyDialog() {
        final boolean hadKey = Prefs.hasClaudeApiKey();
        AlertDialog.Builder builder = new AccentMaterialDialog(requireContext(), R.style.MaterialAlertDialogTheme);
        // The explanation is in the layout, not setMessage, so it scrolls above the keyboard;
        // the builder's themed context gives it the dialog's body text style.
        final ClaudeApiKeyDialogBinding binding =
                ClaudeApiKeyDialogBinding.inflate(LayoutInflater.from(builder.getContext()));
        String current = Prefs.getClaudeApiKey();
        if (current != null) {
            binding.claudeKey.setText(current);
            binding.claudeKey.setSelection(current.length());
        }
        builder.setTitle(R.string.pref_ad_skip_claude_key_title)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.save_label, null)
                .setNegativeButton(R.string.cancel_label, null);
        if (hadKey) {
            builder.setNeutralButton(R.string.claude_api_key_remove, (dialog, which) -> {
                Prefs.setClaudeApiKey(null);
                onClaudeKeyChanged(R.string.claude_api_key_removed);
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (claudeKeyDialog == d) {
                claudeKeyDialog = null;
            }
            if (claudeKeyCheck != null) {
                claudeKeyCheck.dispose();
                claudeKeyCheck = null;
            }
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        claudeKeyDialog = dialog;
        dialog.show();
        binding.claudeKey.requestFocus();
        binding.claudeKey.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                binding.claudeKeyLayout.setError(null);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        // Set after show() so that Save does not close the dialog before the check is done.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            CharSequence text = binding.claudeKey.getText();
            String key = text == null ? "" : text.toString().trim();
            if (key.isEmpty()) {
                if (hadKey) {
                    Prefs.setClaudeApiKey(null);
                    onClaudeKeyChanged(R.string.claude_api_key_removed);
                }
                dialog.dismiss();
                return;
            }
            checkAndSaveClaudeKey(dialog, binding, key);
        });
    }

    private void checkAndSaveClaudeKey(@NonNull AlertDialog dialog,
                                       @NonNull ClaudeApiKeyDialogBinding binding,
                                       @NonNull String key) {
        if (claudeKeyCheck != null) {
            claudeKeyCheck.dispose();
        }
        setDialogBusy(dialog, binding, true);
        binding.claudeKeyLayout.setError(null);
        binding.claudeKeyLayout.setHelperText(getString(R.string.claude_api_key_checking));
        claudeKeyCheck = Completable.fromAction(
                        () -> new ClaudeAdClient(PodcastHttpClient.getHttpClient(), key).checkKey())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    claudeKeyCheck = null;
                    Prefs.setClaudeApiKey(key);
                    dialog.dismiss();
                    onClaudeKeyChanged(R.string.claude_api_key_saved);
                }, error -> {
                    claudeKeyCheck = null;
                    if (error instanceof ClaudeException && ((ClaudeException) error).isKeyRejected()) {
                        setDialogBusy(dialog, binding, false);
                        binding.claudeKeyLayout.setHelperText(null);
                        binding.claudeKeyLayout.setError(getString(R.string.claude_api_key_rejected));
                        return;
                    }
                    // Not a verdict on the key (offline, Anthropic unreachable or overloaded):
                    // keep it, the analysis reports a bad key later anyway.
                    Log.w(TAG, "Could not check the Claude API key", error);
                    Prefs.setClaudeApiKey(key);
                    dialog.dismiss();
                    onClaudeKeyChanged(R.string.claude_api_key_saved_unchecked);
                });
    }

    private static void setDialogBusy(@NonNull AlertDialog dialog,
                                      @NonNull ClaudeApiKeyDialogBinding binding, boolean busy) {
        binding.claudeKey.setEnabled(!busy);
        Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (save != null) {
            save.setEnabled(!busy);
        }
        Button remove = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (remove != null) {
            remove.setEnabled(!busy);
        }
    }

    private void onClaudeKeyChanged(@StringRes int messageRes) {
        updateClaudeKeySummary();
        // 0 means "the global settings changed", not one feed's switch
        EventBus.getDefault().post(new AdSkipChangedEvent(0));
        TopSnackbarUtil.showSnack(getActivity(), messageRes, Toast.LENGTH_SHORT);
    }

    /** The list preference shows the chosen entry in its summary, both on open and after every change. */
    private void showChoiceInSummary(@NonNull String key, @ArrayRes int valuesRes,
                                     @ArrayRes int optionsRes, @StringRes int summaryRes) {
        final Resources res = requireActivity().getResources();
        final Map<String, String> options = new ArrayMap<>();
        String[] keys = res.getStringArray(valuesRes);
        String[] values = res.getStringArray(optionsRes);
        for (int i = 0; i < keys.length; i++) {
            options.put(keys[i], values[i]);
        }

        ListPreference pref = findPreference(key);
        if (pref == null) {
            throw new IllegalArgumentException("Preference with key '" + key + "' is not found");
        }
        pref.setSummary(res.getString(summaryRes, options.get(pref.getValue())));
        pref.setOnPreferenceChangeListener((preference, newValue) -> {
            if (!(newValue instanceof String)) {
                return false;
            }
            pref.setSummary(res.getString(summaryRes, options.get((String) newValue)));
            return true;
        });
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (Prefs.PREF_AD_SKIP_ENABLED.equals(key)
                || Prefs.PREF_AD_SKIP_SENSITIVITY.equals(key)
                || Prefs.PREF_AD_SKIP_ANALYZE_ON_DOWNLOAD.equals(key)
                || Prefs.PREF_AD_SKIP_SHOW_SNACKBAR.equals(key)
                || Prefs.PREF_AD_SKIP_USE_TRANSCRIPTS.equals(key)
                || Prefs.PREF_AD_SKIP_SELF_PROMO.equals(key)
                || Prefs.PREF_AD_SKIP_ON_DEVICE_TRANSCRIPTS.equals(key)) {
            // 0 means "the global settings changed", not one feed's switch
            EventBus.getDefault().post(new AdSkipChangedEvent(0));
        }
    }

    @Override
    public void invalidateSettings() {

    }
}
