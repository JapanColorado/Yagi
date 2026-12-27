package dev.russell.yagi.fragment.pref;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;

import androidx.appcompat.app.AppCompatDialogFragment;

import dev.russell.yagi.common.util.Intents;
import dev.russell.yagi.common.util.PackageUtils;
import dev.russell.yagi.common.views.AccentMaterialDialog;
import dev.russell.yagi.BuildConfig;
import dev.russell.yagi.R;
import dev.russell.yagi.core.util.IntentUtils;
import dev.russell.yagi.core.util.ProjectLinks;
import dev.russell.yagi.databinding.FragmentAboutBinding;

public class AboutFragment extends AppCompatDialogFragment {

    public void shareMyApp() {
        Intents.shareText(getContext(), getString(R.string.share_to_friends_tip, PackageUtils.getAppName(getContext())) + " \n" +
                        ProjectLinks.REPOSITORY,
                "");
    }

    public void showPrivacyPolicy() {
        IntentUtils.openInBrowser(getActivity(), ProjectLinks.PRIVACY_POLICY);
    }

    public void showThirdPartyNotices() {
        IntentUtils.openInBrowser(getActivity(), ProjectLinks.THIRD_PARTY_NOTICES);
    }

    public void showOpensource() {
        IntentUtils.openInBrowser(getActivity(), ProjectLinks.REPOSITORY);
    }

    @Override
    // android.support.v7.app.AppCompatDialogFragment, android.support.v4.app.DialogFragment
    public Dialog onCreateDialog(Bundle bundle) {
        FragmentAboutBinding binding = FragmentAboutBinding.inflate(LayoutInflater.from(getActivity()));
        binding.versionText.setText(getString(R.string.version, BuildConfig.VERSION_NAME));

        binding.shareApp.setOnClickListener(v -> shareMyApp());
        binding.privacyPolicy.setOnClickListener(v -> showPrivacyPolicy());
        binding.thirdPartyNotices.setOnClickListener(v -> showThirdPartyNotices());
        binding.opensource.setOnClickListener(v -> showOpensource());
        return new AccentMaterialDialog(getContext(), R.style.MaterialAlertDialogTheme).setView(binding.getRoot()).create();
    }
}
