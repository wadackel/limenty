package dev.wadackel.limenty

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.window.layout.WindowMetricsCalculator
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.lock.Authentication
import dev.wadackel.limenty.lock.UnlockPrompt
import dev.wadackel.limenty.shortcut.OpenHostIntent
import dev.wadackel.limenty.shortcut.OpenHostRequest
import dev.wadackel.limenty.shortcut.toOpenHost
import dev.wadackel.limenty.ui.LimentyApp
import dev.wadackel.limenty.ui.theme.LimentyTheme
import dev.wadackel.limenty.ui.theme.enableLimentyEdgeToEdge
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity :
    ComponentActivity(),
    UnlockPrompt {
    private val log = TermLog.logger(LogTags.LIFECYCLE)
    private val resizeLog = TermLog.logger(LogTags.RESIZE)
    private val shortcutLog = TermLog.logger(LogTags.SHORTCUT)

    // Held by the activity, not the container: a tap whose screen died before it was handled is not
    // one to carry out for the next screen, which nobody asked for.
    private val openRequests = MutableStateFlow<OpenHostRequest?>(null)
    private var openRequestCount = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        enableLimentyEdgeToEdge()
        super.onCreate(savedInstanceState)
        log.i("activity.create", "restored" to (savedInstanceState != null))
        logWindowMetrics("create")

        requestNotificationPermissionIfNeeded()

        // The switcher's thumbnail is a screenshot the system takes of the window, and the app's
        // content would sit in it. Hidden rather than blocking screenshots with FLAG_SECURE, which
        // stay allowed; before Android 13 there is no way to do the first without the second.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)

        val container = (application as LimentyApplication).container
        container.lock.prompt = this
        // Only a fresh start: a restored activity still holds the intent it was first created from.
        takeOpenRequest(intent, freshStart = savedInstanceState == null)
        setContent {
            LimentyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LimentyApp(
                        container = container,
                        openHostRequests = openRequests,
                        onOpenHostRequestTaken = { taken -> openRequests.compareAndSet(taken, null) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeOpenRequest(intent, freshStart = true)
    }

    /**
     * Notes a shortcut's or a widget row's request to open a host. The launcher icon and the
     * keep-alive notification arrive here too and are not requests.
     */
    private fun takeOpenRequest(intent: Intent?, freshStart: Boolean) {
        when (val read = intent?.toOpenHost(freshStart) ?: OpenHostIntent.NotARequest) {
            is OpenHostIntent.Open -> openRequests.value = OpenHostRequest(read.hostId, ++openRequestCount)
            is OpenHostIntent.Ignored -> shortcutLog.i("shortcut.ignored", "reason" to read.reason.logName)
            OpenHostIntent.NotARequest -> Unit
        }
    }

    /**
     * The keep-alive service needs a visible notification, and from Android 13 that needs consent.
     * Denial is not fatal — the session simply loses its best-effort protection in the background —
     * so the result is logged rather than acted on.
     */
    private fun requestNotificationPermissionIfNeeded() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            log.i("notifications.permission", "granted" to allowed)
        }.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // Discovery follows the activity rather than the host list: a reconnect from the terminal
    // needs a LAN host's current address as much as a tap in the list does.
    override fun onStart() {
        // Before the first frame of a return: an app that is locked must never draw a frame of what
        // it holds, so whether it is locked is settled before anything below can compose.
        (application as LimentyApplication).container.lock.onForeground()
        super.onStart()
        log.i("activity.start")
        (application as LimentyApplication).container.lan.start()
    }

    override fun onStop() {
        super.onStop()
        log.i("activity.stop")
        val container = (application as LimentyApplication).container
        container.lan.stop()
        // A fold or a resize can restart the activity, and that is not the app being left.
        if (!isChangingConfigurations) container.lock.onBackground()
    }

    override fun onDestroy() {
        super.onDestroy()
        log.i("activity.destroy", "finishing" to isFinishing)
        val lock = (application as LimentyApplication).container.lock
        if (lock.prompt === this) lock.prompt = null
    }

    /**
     * The device's own sheet, with its PIN, pattern or password as well as a strong biometric: what
     * the Keystore key accepts. No negative button — the platform forbids one beside the device
     * credential — so cancelling is Back or a touch outside, and arrives as an error.
     */
    override fun authenticate(onResult: (Authentication) -> Unit) {
        val prompt = BiometricPrompt.Builder(this)
            .setTitle("Unlock Limenty")
            .setSubtitle("Use your fingerprint or screen lock")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(
            CancellationSignal(),
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(Authentication.Succeeded)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onResult(Authentication.Declined(errorCode))
                }
            },
        )
    }

    /**
     * The manifest claims every size-affecting config change, so this callback is the only place
     * a fold, rotation or split-screen resize becomes observable — and those are exactly the
     * events a PTY-size bug has to be reconstructed from.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        resizeLog.i(
            "config.change",
            "orientation" to newConfig.orientation,
            "screenWidthDp" to newConfig.screenWidthDp,
            "screenHeightDp" to newConfig.screenHeightDp,
            "smallestWidthDp" to newConfig.smallestScreenWidthDp,
            "density" to newConfig.densityDpi,
            "keyboard" to newConfig.keyboard,
            "hardKeyboardHidden" to newConfig.hardKeyboardHidden,
        )
        logWindowMetrics("config")
    }

    private fun logWindowMetrics(cause: String) {
        val metrics = WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(this)
        val bounds = metrics.bounds
        resizeLog.i(
            "window.metrics",
            "cause" to cause,
            "width" to bounds.width(),
            "height" to bounds.height(),
            "density" to resources.displayMetrics.density,
        )
    }
}
