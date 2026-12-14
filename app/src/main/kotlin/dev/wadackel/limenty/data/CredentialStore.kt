package dev.wadackel.limenty.data

import android.app.KeyguardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.annotation.VisibleForTesting
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Stores host passwords behind the device's own authentication.
 *
 * Each password is encrypted with a fresh AES-GCM data key, and that key is wrapped with the public
 * half of an RSA key pair held in the Android Keystore. Wrapping needs no authentication, because
 * only private-key operations are gated, so a password typed minutes after the app was unlocked is
 * still kept. Unwrapping is the gated operation: the private key accepts the device's PIN, pattern,
 * password or a strong biometric within [WINDOW_SECONDS] of its use, and the passwords it opens are
 * held in memory for as long as the app stays unlocked. A hybrid wrap rather than RSA over the
 * password itself, so a long password is kept like any other instead of hitting OAEP's size limit.
 *
 * Credentials are never on disk in plaintext. The key never leaves the keystore, so the ciphertext
 * in shared preferences is useless on its own — including in a backup, which is also why the
 * manifest disables backup entirely.
 *
 * A read never creates a key. Creating one on a read is how a ciphertext written under an old key
 * meets a new one and reads as "cannot be decrypted" when the truth is "the screen lock it was
 * bound to is gone"; the key is created only by [reconcile], after the lost check.
 */
class CredentialStore(
    context: Context,
    private val deviceSecure: () -> Boolean = { context.getSystemService(KeyguardManager::class.java).isDeviceSecure },
) {
    private val log = TermLog.logger(LogTags.STORAGE)
    private val applicationContext = context.applicationContext

    // Opened on first use, not here: `getSharedPreferences` reads the file rather than promising
    // to, and every caller below already runs on [Dispatchers.IO].
    private val preferences by lazy { applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE) }

    // Kept apart from the ciphertexts so that a host id can never be mistaken for a record, and so
    // that clearing the passwords does not clear the explanation owed to their hosts.
    private val bookkeeping by lazy { applicationContext.getSharedPreferences(BOOKKEEPING_NAME, Context.MODE_PRIVATE) }

    /** Serialises every read and write of the key, the ciphertexts and the unlocked passwords. */
    private val lock = Any()

    @Volatile
    private var unlocked: Map<String, StoredPassword>? = null

    // Guards [unlocked] and [generation] on their own, so that [lock] never waits for the key: it is
    // called on the main thread by the screen going off, and the key is being used under [lock].
    private val held = Any()
    private var generation = 0

    /** Whether passwords are held in memory. */
    @VisibleForTesting
    internal val isOpen: Boolean get() = unlocked != null

    private val _lostHosts = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Hosts whose kept password was deleted because the screen lock it was bound to changed, and
     * which have not typed one since. The prompt for such a host says why it asks.
     */
    val lostHosts: StateFlow<Set<String>> = _lostHosts.asStateFlow()

    /** Whether this device can keep a password at all: only a secure screen lock can hold the key. */
    fun canKeep(): Boolean = deviceSecure()

    /**
     * Brings the store into a state it can be read in, and reports whether anything had to be
     * discarded. Safe to call as often as is useful: at startup, at unlock and before a read.
     *
     * In this order, because each step depends on the one before: passwords from the previous
     * format and its key are deleted; then, if a ciphertext exists and the key it needs is gone,
     * the ciphertexts are deleted and their hosts remembered; only then may a key be created.
     */
    fun reconcile(createKey: Boolean = true): Unit = synchronized(lock) {
        migrateOnce()
        // Before the lost check, which adds to the marks: reading them afterwards would replace what
        // this process has not seen yet with what it has just written.
        if (_lostHosts.value.isEmpty()) _lostHosts.value = bookkeeping.getStringSet(LOST_HOSTS, emptySet()).orEmpty().toSet()
        val secure = deviceSecure()
        val stored = storedHosts()
        if (stored.isNotEmpty()) lostCause(secure)?.let { discardLost(stored, it) }
        if (createKey && secure && !keyExists()) generateKey()
    }

    /**
     * Stores the password, or says why it could not.
     *
     * The failure is returned as well as logged: a Keystore that refuses is usually going to keep
     * refusing, and the caller has to decide what a host with no stored password means rather
     * than find out at the next connection attempt.
     */
    fun save(hostId: String, password: String): Result<Unit> = runCatching {
        synchronized(lock) {
            reconcile()
            check(deviceSecure()) { "this device has no secure screen lock to keep a password behind" }
            val encoded = wrap(publicKey(), password.toByteArray(Charsets.UTF_8))
            // Committed rather than applied: `apply` writes on a background thread and reports
            // nothing, which is the same silence this call is here to end.
            val written = preferences.edit().putString(hostId, encoded).commit()
            check(written) { "the credential store rejected the write" }
            changeHeld { it?.plus(hostId to StoredPassword.Present(password)) }
            clearLostMark(hostId)
        }
        log.i("credential.saved", "hostId" to hostId)
    }.onFailure { log.e(it, "credential.saveFailed", "hostId" to hostId) }

    /**
     * What is kept for the host, from the passwords the last unlock opened. Never decrypts, never
     * creates a key: while the app is locked the answer is [StoredPassword.Locked], which is not
     * "nothing kept" and must never be treated as it.
     */
    fun load(hostId: String): StoredPassword = try {
        synchronized(lock) {
            reconcile(createKey = false)
            when {
                hostId in _lostHosts.value -> StoredPassword.Lost
                !deviceSecure() -> StoredPassword.Absent
                else -> unlocked?.let { it[hostId] ?: StoredPassword.Absent } ?: StoredPassword.Locked
            }
        }
    } catch (failure: Exception) {
        // A Keystore that cannot be asked is not an empty store: a caller that read it as one would
        // dial with nothing.
        log.w(failure, "credential.loadFailed", "hostId" to hostId)
        StoredPassword.Unreadable
    }

    /**
     * Tries to open the store with what the device has already authenticated, and says what is
     * missing if that is not enough. Runs off the main thread.
     *
     * The key is used for real, on a throwaway value, whether or not anything is stored: an app
     * whose passwords happen to be absent is still locked, and unlocking it has to cost the same
     * authentication.
     */
    fun unlock(): UnlockResult = synchronized(lock) {
        val startedAt = synchronized(held) { generation }
        reconcile()
        if (!deviceSecure()) {
            return if (publish(startedAt, emptyMap())) UnlockResult.NoScreenLock else UnlockResult.Relocked
        }
        try {
            val probe = ByteArray(PROBE_BYTES).also(SecureRandom()::nextBytes)
            check(unwrapWithPrivateKey(wrapKey(publicKey(), probe)).contentEquals(probe)) { "the key returned something else" }
        } catch (_: UserNotAuthenticatedException) {
            return UnlockResult.NeedsAuthentication
        } catch (failure: Exception) {
            if (failure.isInvalidated()) {
                discardLost(storedHosts(), "invalidated")
                return UnlockResult.NeedsAuthentication
            }
            log.w(failure, "credential.unlockFailed")
            return UnlockResult.Failed
        }
        val opened = HashMap<String, StoredPassword>()
        try {
            storedHosts().forEach { hostId -> opened[hostId] = open(hostId) }
        } catch (_: UserNotAuthenticatedException) {
            // The window ended between the probe and the last password: not Unreadable, which would
            // ask for a password that is kept.
            return UnlockResult.NeedsAuthentication
        }
        if (!publish(startedAt, opened)) return UnlockResult.Relocked
        UnlockResult.Opened(opened.size)
    }

    /** Drops the passwords the last unlock opened. The ciphertexts stay where they are. */
    fun lock() {
        synchronized(held) {
            generation += 1
            unlocked = null
        }
    }

    private inline fun changeHeld(change: (Map<String, StoredPassword>?) -> Map<String, StoredPassword>?) {
        synchronized(held) { unlocked = change(unlocked) }
    }

    /** Publishes what an unlock opened, unless the store was locked while it was being opened. */
    private fun publish(startedAt: Int, opened: Map<String, StoredPassword>): Boolean = synchronized(held) {
        if (generation != startedAt) return@synchronized false
        unlocked = opened
        true
    }

    /**
     * Whether something is stored, without decrypting it: a screen that only has to say "a password
     * is kept" must not be able to read one.
     */
    fun isStored(hostId: String): Boolean = preferences.contains(hostId)

    /** Removes the password, or says why it is still there. */
    fun forget(hostId: String): Result<Unit> = runCatching {
        synchronized(lock) {
            // Committed rather than applied, as in [save]: a save that goes on to write a new
            // destination must know the old password is gone before it does.
            check(preferences.edit().remove(hostId).commit()) { "the credential store rejected the removal" }
            changeHeld { it?.minus(hostId) }
            clearLostMark(hostId)
        }
        log.i("credential.forgotten", "hostId" to hostId)
    }.onFailure { log.e(it, "credential.forgetFailed", "hostId" to hostId) }

    /**
     * A password was typed for the host, so the question the lost mark stands for has been asked
     * and answered. Without this a host would explain itself at every connection until a password
     * could be kept, which on a device that has no screen lock is for ever.
     */
    fun settleLostMark(hostId: String): Unit = synchronized(lock) { clearLostMark(hostId) }

    private fun storedHosts(): Set<String> = preferences.all.keys.toSet()

    private fun clearLostMark(hostId: String) {
        val marks = _lostHosts.value
        if (hostId !in marks) return
        val remaining = marks - hostId
        bookkeeping.edit().putStringSet(LOST_HOSTS, remaining).commit()
        _lostHosts.value = remaining
    }

    private fun migrateOnce() {
        if (bookkeeping.getInt(FORMAT, 0) >= FORMAT_VERSION) return
        // Everything stored so far is from the format that needed no authentication, and its key was
        // never bound to the screen lock. Neither is kept: the key is replaced, and so each host asks
        // once. Not a "lost" key, so the hosts are not marked: nothing about the screen lock changed.
        val count = preferences.all.size
        // The old key is unused and harmless once its ciphertexts are gone, so failing to delete it
        // must not keep the passwords it protected from being deleted.
        runCatching {
            val keyStore = keyStore()
            if (keyStore.containsAlias(LEGACY_KEY_ALIAS)) keyStore.deleteEntry(LEGACY_KEY_ALIAS)
        }.onFailure { log.w(it, "credential.legacyKeyNotDeleted") }
        check(preferences.edit().clear().commit()) { "the credential store rejected the migration" }
        check(bookkeeping.edit().putInt(FORMAT, FORMAT_VERSION).commit()) { "the credential store rejected the migration" }
        log.i("credential.migrated", "deleted" to count)
    }

    private fun discardLost(hosts: Set<String>, cause: String) {
        if (keyExists()) keyStore().deleteEntry(KEY_ALIAS)
        check(preferences.edit().clear().commit()) { "the credential store rejected the removal" }
        val marked = _lostHosts.value + hosts
        bookkeeping.edit().putStringSet(LOST_HOSTS, marked).commit()
        _lostHosts.value = marked
        // What the unlock opened is gone with the ciphertexts, but whether the app is unlocked is not
        // this store's to change: an unlocked app with nothing kept is a state, a locked one is not.
        changeHeld { held -> held?.let { emptyMap() } }
        log.w("credential.lost", "count" to hosts.size, "cause" to cause)
    }

    /**
     * Why the key a stored password needs can no longer be used, or null while it can. The device no
     * longer secure, the key gone, and the key invalidated all come to the same thing — the passwords
     * cannot be read again — and which of them it was is only for the log.
     */
    private fun lostCause(secure: Boolean): String? {
        if (!secure) return "noScreenLock"
        // Asked twice: the Keystore answers "no such key" for some transient errors as well, and what
        // follows from a wrong "absent" is every kept password deleted.
        if (!keyExists()) {
            Thread.sleep(ABSENT_RECHECK_MILLIS)
            if (!keyExists()) return "keyAbsent"
        }
        return try {
            // Initialising is enough to learn the key was invalidated, and it does not need the
            // user to have authenticated: that is a different exception, and not a loss.
            Cipher.getInstance(RSA_TRANSFORMATION).init(Cipher.DECRYPT_MODE, privateKey(), OAEP_SPEC)
            null
        } catch (_: UserNotAuthenticatedException) {
            null
        } catch (failure: Exception) {
            if (failure.isInvalidated()) {
                "invalidated"
            } else {
                log.w(failure, "credential.keyCheckFailed")
                null
            }
        }
    }

    private fun open(hostId: String): StoredPassword = try {
        val encoded = preferences.getString(hostId, null)
        if (encoded == null) {
            StoredPassword.Absent
        } else {
            StoredPassword.Present(String(unwrap(encoded), Charsets.UTF_8))
        }
    } catch (failure: Exception) {
        if (failure is UserNotAuthenticatedException || failure.cause is UserNotAuthenticatedException) {
            throw UserNotAuthenticatedException()
        }
        log.w(failure, "credential.loadFailed", "hostId" to hostId)
        StoredPassword.Unreadable
    }

    private fun Exception.isInvalidated() = this is KeyPermanentlyInvalidatedException ||
        cause is KeyPermanentlyInvalidatedException

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun keyExists(): Boolean = keyStore().containsAlias(KEY_ALIAS)

    private fun privateKey(): PrivateKey = checkNotNull(keyStore().getKey(KEY_ALIAS, null) as? PrivateKey) {
        "the credential key is missing"
    }

    /**
     * Rebuilt from its encoding so the wrap runs in the software provider: a Keystore-backed public
     * key would route the operation through the Keystore, which is slower and has its own opinion
     * about the OAEP digests.
     */
    private fun publicKey(): PublicKey {
        val certificate = checkNotNull(keyStore().getCertificate(KEY_ALIAS)) { "the credential key is missing" }
        return KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_RSA)
            .generatePublic(X509EncodedKeySpec(certificate.publicKey.encoded))
    }

    private fun generateKey() {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEYSTORE)
        generator.initialize(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(RSA_BITS)
                // SHA-1 as well as SHA-256: before Android 14 the Keystore's OAEP uses SHA-1 for its
                // mask function whatever the main digest is.
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setUserAuthenticationRequired(true)
                // The device credential counts as well as a strong biometric, which is also what
                // keeps the key valid when a fingerprint is added: only keys bound to biometrics
                // alone are invalidated by that.
                .setUserAuthenticationParameters(
                    WINDOW_SECONDS,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                )
                .setInvalidatedByBiometricEnrollment(false)
                .build(),
        )
        generator.generateKeyPair()
        log.i("credential.keyCreated", "windowSeconds" to WINDOW_SECONDS)
    }

    private fun wrap(publicKey: PublicKey, password: ByteArray): String {
        val dataKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES).apply { init(DATA_KEY_BITS) }.generateKey()
        val cipher = Cipher.getInstance(DATA_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, dataKey)
        // The IV is generated per encryption and stored beside the ciphertext; reusing one
        // with GCM would leak the plaintext relationship between two saves. The data key is fresh as
        // well, so it could not be reused here even by mistake.
        val sealed = cipher.iv + cipher.doFinal(password)
        return FORMAT_PREFIX + android.util.Base64.encodeToString(wrapKey(publicKey, dataKey.encoded) + sealed, android.util.Base64.NO_WRAP)
    }

    private fun wrapKey(publicKey: PublicKey, secret: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(RSA_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, publicKey, OAEP_SPEC)
        return cipher.doFinal(secret)
    }

    private fun unwrapWithPrivateKey(wrapped: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(RSA_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, privateKey(), OAEP_SPEC)
        return cipher.doFinal(wrapped)
    }

    private fun unwrap(encoded: String): ByteArray {
        check(encoded.startsWith(FORMAT_PREFIX)) { "the stored entry is not in the current format" }
        val payload = android.util.Base64.decode(encoded.removePrefix(FORMAT_PREFIX), android.util.Base64.NO_WRAP)
        check(payload.size > WRAPPED_KEY_BYTES + IV_LENGTH) { "the stored entry is too short to hold a key and an IV" }
        val dataKey = unwrapWithPrivateKey(payload.copyOfRange(0, WRAPPED_KEY_BYTES))
        val cipher = Cipher.getInstance(DATA_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(dataKey, KeyProperties.KEY_ALGORITHM_AES),
            GCMParameterSpec(TAG_LENGTH_BITS, payload, WRAPPED_KEY_BYTES, IV_LENGTH),
        )
        return cipher.doFinal(payload, WRAPPED_KEY_BYTES + IV_LENGTH, payload.size - WRAPPED_KEY_BYTES - IV_LENGTH)
    }

    companion object {
        /**
         * How long after the device authenticated the key may be used. One figure for the key and
         * for the promise the app makes ("right after you unlock the phone"); changing it means a
         * new key, so every kept password is typed once more.
         */
        const val WINDOW_SECONDS = 60

        private const val PREFERENCES_NAME = "limenty-credentials"
        private const val BOOKKEEPING_NAME = "limenty-credentials-state"
        private const val FORMAT = "format"
        private const val FORMAT_VERSION = 2
        private const val FORMAT_PREFIX = "v2:"
        private const val LOST_HOSTS = "lostHosts"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "limenty-credential-lock-key"
        private const val LEGACY_KEY_ALIAS = "limenty-credential-key"
        private const val RSA_TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        private const val DATA_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val RSA_BITS = 2048
        private const val WRAPPED_KEY_BYTES = RSA_BITS / 8
        private const val DATA_KEY_BITS = 256
        private const val IV_LENGTH = 12
        private const val TAG_LENGTH_BITS = 128
        private const val PROBE_BYTES = 16
        private const val ABSENT_RECHECK_MILLIS = 150L

        // The same parameters on both sides. The Keystore's OAEP takes SHA-1 for the mask function
        // before Android 14, and a mismatch decrypts to a padding error, which would read as a
        // password that cannot be opened rather than as the bug it is.
        private val OAEP_SPEC = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    }
}

/** What [CredentialStore.unlock] found. */
sealed interface UnlockResult {
    /** The device had authenticated inside the key's window; [count] stored passwords were opened. */
    data class Opened(val count: Int) : UnlockResult

    /** The app was locked again while the key was being opened, so nothing was opened. */
    data object Relocked : UnlockResult

    /** Nothing can be locked on a device with no secure screen lock, and nothing is kept there. */
    data object NoScreenLock : UnlockResult

    /** The key needs the device's authentication, which the system prompt asks for. */
    data object NeedsAuthentication : UnlockResult

    /** The Keystore refused for a reason that authenticating will not fix. */
    data object Failed : UnlockResult
}

/** What [CredentialStore.load] found for a host. */
sealed interface StoredPassword {
    /** Nothing was ever kept, or it was forgotten. */
    data object Absent : StoredPassword

    /** Something is kept and could not be decrypted. */
    data object Unreadable : StoredPassword

    /** The app is locked, so nothing can be said about what is kept. Not the same as nothing kept. */
    data object Locked : StoredPassword

    /** The screen lock the kept password was bound to changed, and the password was deleted. */
    data object Lost : StoredPassword

    data class Present(val password: String) : StoredPassword {
        override fun toString(): String = "Present(password=<redacted>)"
    }
}
