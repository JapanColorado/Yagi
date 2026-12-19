package dev.russell.yagi.common.activity

import dev.russell.yagi.common.util.BasePreferenceUtil
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import dev.russell.yagi.common.theme.YagiTheme

open class DialogActivity : AppCompatActivity(){
    override fun onCreate(savedInstanceState: Bundle?) {
        updateTheme()
        BasePreferenceUtil.instance(this)
        super.onCreate(savedInstanceState)
    }

    private fun updateTheme() {
        YagiTheme.apply(this)
    }
}
