package dev.wadackel.limenty

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Puts the emulator in the state the app's lock expects, so a test that opens the app or the
 * credential key is not left standing at the system's PIN sheet.
 *
 * Gives the device a PIN when it has none and then authenticates with it, which is what opens the
 * key's window; tests that need the window shut wait it out or clear the PIN themselves. Refuses
 * anything that is not an emulator: setting and clearing a screen lock is not something to do to
 * the phone somebody uses, and clearing one deletes the key behind their kept passwords.
 */
class DeviceAuthentication : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            authenticate()
            base.evaluate()
        }
    }

    companion object {
        /** The PIN the emulator carries; `-e screenLockPin` on the runner changes it. */
        val pin: String
            get() = InstrumentationRegistry.getArguments().getString("screenLockPin") ?: "1234"

        private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

        val isSecure: Boolean
            get() = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

        /** Sets the PIN if there is none, then authenticates with it. */
        fun authenticate() {
            requireEmulator()
            var said = ""
            if (!isSecure) {
                // The CI image ships with the lock screen disabled, which refuses a credential.
                shell("locksettings set-disabled false")
                said = shellWithErrors("locksettings set-pin $pin")
                // The change can land a moment after the command returns.
                repeat(20) { if (!isSecure) Thread.sleep(250) }
            }
            check(isSecure) {
                "the emulator has no screen lock and one could not be set: locksettings said '$said', " +
                    "get-disabled '${shell("locksettings get-disabled").trim()}', " +
                    "verify '${shellWithErrors("locksettings verify --old $pin")}'"
            }
            shell("locksettings verify --old $pin")
        }

        /** Removes the screen lock, which deletes every key that was bound to it. */
        fun clear() {
            requireEmulator()
            shell("locksettings clear --old $pin")
            check(!isSecure) { "the screen lock could not be removed" }
        }

        private fun requireEmulator() {
            val emulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.startsWith("generic")
            check(emulator) {
                "refusing to change the screen lock of ${Build.MODEL}, which is not an emulator"
            }
        }

        /** Standard output and standard error of [command], for saying what a failure was. */
        private fun shellWithErrors(command: String): String {
            val streams = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRwe(command)
            // The three are standard output, standard input and standard error, in that order.
            // Stdin first: a command that waits on it never ends, and with it the whole suite.
            streams[1].close()
            val err = StringBuilder()
            val reader = Thread { err.append(ParcelFileDescriptor.AutoCloseInputStream(streams[2]).use { it.readBytes().toString(Charsets.UTF_8) }) }
            reader.start()
            val out = ParcelFileDescriptor.AutoCloseInputStream(streams[0]).use { it.readBytes().toString(Charsets.UTF_8) }
            reader.join(5_000)
            return "out=${out.trim()} err=${err.toString().trim()}"
        }

        private fun shell(command: String): String {
            val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }
}
