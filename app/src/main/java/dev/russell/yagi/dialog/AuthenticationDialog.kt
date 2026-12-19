package dev.russell.yagi.dialog

import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.R
import dev.russell.yagi.databinding.AuthenticationDialogBinding
import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater

/**
 * Displays a dialog with a username and a password field; the password field shows or hides its
 * text with its own end icon.
 */
abstract class AuthenticationDialog(
    context: Context?, titleRes: Int, enableUsernameField: Boolean,
    usernameInitialValue: String?, passwordInitialValue: String?
) : AccentMaterialDialog(
    requireNotNull(context) { "AuthenticationDialog needs a context" },
    R.style.MaterialAlertDialogTheme
) {
    protected open fun onCancelled() {}
    protected abstract fun onConfirmed(username: String?, password: String?)

    init {
        setTitle(titleRes)
        val viewBinding = AuthenticationDialogBinding.inflate(LayoutInflater.from(context))
        setView(viewBinding.root)
        viewBinding.usernameEditText.isEnabled = enableUsernameField
        if (usernameInitialValue != null) {
            viewBinding.usernameEditText.setText(usernameInitialValue)
        }
        if (passwordInitialValue != null) {
            viewBinding.passwordEditText.setText(passwordInitialValue)
        }
        setOnCancelListener { dialog: DialogInterface? -> onCancelled() }
        setNegativeButton(R.string.cancel_label) { dialog: DialogInterface?, which: Int -> onCancelled() }
        setPositiveButton(R.string.confirm_label) { dialog: DialogInterface?, which: Int ->
            onConfirmed(
                viewBinding.usernameEditText.text.toString(),
                viewBinding.passwordEditText.text.toString()
            )
        }
    }
}