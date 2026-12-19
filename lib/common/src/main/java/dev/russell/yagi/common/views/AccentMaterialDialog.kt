package dev.russell.yagi.common.views

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The app's alert dialog builder. It is a plain [MaterialAlertDialogBuilder]: the look (panel
 * colour, corners, title, body and accent buttons) comes from the theme's
 * `materialAlertDialogTheme` (lib/common values/yagi_dialogs.xml), so nothing is tinted here.
 */
open class AccentMaterialDialog(context: Context, materialAlertDialogTheme: Int = 0) :
    MaterialAlertDialogBuilder(context, materialAlertDialogTheme)
