/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package dev.russell.yagi.activity

import dev.russell.yagi.R
import dev.russell.yagi.databinding.ActivityLockScreenBinding
import dev.russell.yagi.fragment.AudioPlayerFragment
import android.app.KeyguardManager
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.core.content.getSystemService
import dev.russell.yagi.theme.util.VersionUtils
import dev.russell.yagi.common.extensions.setEdgeToEdgeOrImmersive
import dev.russell.yagi.common.extensions.setStatusBarColor
import dev.russell.yagi.common.extensions.setTaskDescriptionColorAuto
import com.r0adkll.slidr.Slidr
import com.r0adkll.slidr.model.SlidrConfig
import com.r0adkll.slidr.model.SlidrListener
import com.r0adkll.slidr.model.SlidrPosition

class LockScreenActivity : SimpleToolbarActivity() {
    private lateinit var binding: ActivityLockScreenBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lockScreenInit()
        binding = ActivityLockScreenBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setTaskDescriptionColorAuto()
        setEdgeToEdgeOrImmersive(R.id.status_bar, true)
        setStatusBarColor(Color.TRANSPARENT, R.id.status_bar)

        val config = SlidrConfig.Builder().listener(object : SlidrListener {
            override fun onSlideStateChanged(state: Int) {
            }

            override fun onSlideChange(percent: Float) {
            }

            override fun onSlideOpened() {
            }

            override fun onSlideClosed(): Boolean {
                if (VersionUtils.hasOreo()) {
                    val keyguardManager =
                        getSystemService<KeyguardManager>()
                    keyguardManager?.requestDismissKeyguard(this@LockScreenActivity, null)
                }
                finish()
                return true
            }
        }).position(SlidrPosition.BOTTOM).build()

        Slidr.attach(this, config)

        if (supportFragmentManager.findFragmentByTag(AudioPlayerFragment.TAG) == null) {
            val transaction = getSupportFragmentManager().beginTransaction()
            transaction.replace(
                R.id.audioplayerFragment,
                AudioPlayerFragment(),
                AudioPlayerFragment.TAG
            )
            transaction.commit()
        }

    }

    @Suppress("Deprecation")
    private fun lockScreenInit() {
        if (VersionUtils.hasOreoMR1()) {
            setShowWhenLocked(true)
            val keyguardManager = getSystemService<KeyguardManager>()
            keyguardManager?.requestDismissKeyguard(this, null)
        } else {
            this.window.addFlags(
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
            )
        }
    }

}
