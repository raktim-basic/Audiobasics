package com.rkd.audiobasics

import android.app.Application
import android.util.Log
import com.rkd.audiobasics.api.account.AccountManager
import com.rkd.audiobasics.api.account.LibraryUpload
import com.rkd.audiobasics.api.account.PlaylistAccess
import com.rkd.audiobasics.api.cipher.CipherDeobfuscator
import com.rkd.audiobasics.ui.DebugLogCollector
import com.rkd.audiobasics.utils.EasterEggUtils
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber

@HiltAndroidApp
class AudiobasicsApp : Application() {
    override fun onCreate() {
        super.onCreate()

        Timber.plant(object : Timber.DebugTree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                super.log(priority, tag, message, t)
                DebugLogCollector.add(
                    priority,
                    tag,
                    message + (t?.let { " | ${it.message}" } ?: "")
                )
            }
        })

        CipherDeobfuscator.initialize(this)
        AccountManager.init(this)
        com.rkd.audiobasics.api.account.LibraryFlow.init(this)
        LibraryUpload.init(this)
        PlaylistAccess.init(this)
        EasterEggUtils.applyAnniversaryIcon(this)
        Timber.d("AudiobasicsApp started")
    }
}
