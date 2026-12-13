package dev.wadackel.limenty.data

import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.core.transport.TransportError

/** Why a connection has to ask for a password rather than use one. */
enum class AskReason(val logName: String) {
    /** The host asks every time, so the store is never consulted. */
    AskEveryTime("askEveryTime"),

    /** The host keeps its password and none is kept yet. */
    Absent("absent"),

    /** A password is kept and cannot be read. */
    Unreadable("unreadable"),

    /** The screen lock a kept password was bound to changed, so it was deleted. */
    Lost("lost"),
}

/** The one answer to "which password does this connection use". */
sealed interface PasswordChoice {
    /** Always non-empty: a login with an empty password is a failed login on the server. */
    data class Use(val password: String) : PasswordChoice {
        override fun toString(): String = "Use(password=<redacted>)"
    }

    data class Ask(val reason: AskReason) : PasswordChoice

    /**
     * The app is locked, so the store cannot say what is kept. Neither a password nor a question:
     * answering "ask" would show the password prompt over a host that has one, and answering "use"
     * has nothing to use. The caller unlocks and decides again.
     */
    data object Locked : PasswordChoice
}

/**
 * Settles which password a connection to a host uses, before anything is dialled.
 *
 * A password just typed wins. A host that asks every time never reads the store. A locked store is
 * neither an answer nor a question. Everything else that does not come to a non-empty password is a
 * question for the user, never an attempt with what is left over.
 */
suspend fun choosePassword(
    keepsPassword: Boolean,
    typed: String?,
    readStored: suspend () -> StoredPassword,
): PasswordChoice {
    if (!typed.isNullOrEmpty()) return PasswordChoice.Use(typed)
    if (!keepsPassword) return PasswordChoice.Ask(AskReason.AskEveryTime)
    return when (val stored = readStored()) {
        is StoredPassword.Present ->
            if (stored.password.isEmpty()) PasswordChoice.Ask(AskReason.Absent) else PasswordChoice.Use(stored.password)
        StoredPassword.Absent -> PasswordChoice.Ask(AskReason.Absent)
        StoredPassword.Unreadable -> PasswordChoice.Ask(AskReason.Unreadable)
        StoredPassword.Lost -> PasswordChoice.Ask(AskReason.Lost)
        StoredPassword.Locked -> PasswordChoice.Locked
    }
}

/** What a finished connection attempt does to the stored password. */
enum class AfterConnect { Keep, Forget, Nothing }

/**
 * A typed password that signed in is kept, so a typo never is. A stored one the server refused is
 * forgotten, because left in place the next tap would fail the same login again. Anything else
 * leaves the store as it was.
 */
fun afterConnect(typed: String?, usedStored: Boolean, outcome: ConnectionState): AfterConnect = when {
    typed != null && outcome is ConnectionState.Connected -> AfterConnect.Keep
    usedStored && outcome is ConnectionState.Disconnected && outcome.error is TransportError.Authentication -> AfterConnect.Forget
    else -> AfterConnect.Nothing
}
