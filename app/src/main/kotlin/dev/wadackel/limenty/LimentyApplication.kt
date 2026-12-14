package dev.wadackel.limenty

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.log.AppLogging

class LimentyApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Before anything that could read from disk, so the first offender is still on the stack.
        installStrictMode()
        AppLogging.install(this)
        container = AppContainer(this)
        // Held for the life of the process: the app locks with the phone whether or not it is on
        // screen. A system broadcast, so it cannot be declared in the manifest.
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = container.lock.onScreenOff()
            },
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            RECEIVER_NOT_EXPORTED,
        )
        TermLog.logger(LogTags.LIFECYCLE).i(
            "app.create",
            "versionName" to BuildConfig.VERSION_NAME,
            "debug" to BuildConfig.DEBUG,
        )
    }
}
