package dev.wadackel.limenty.data

import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.core.transport.TransportError
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PasswordChoiceTest {
    private var reads = 0

    private suspend fun choose(keeps: Boolean = true, typed: String? = null, stored: StoredPassword = StoredPassword.Absent) = choosePassword(keeps, typed) {
        reads++
        stored
    }

    @Test
    fun `a host that keeps its password uses the one that is kept`() = runTest {
        assertThat(choose(stored = StoredPassword.Present("hunter2"))).isEqualTo(PasswordChoice.Use("hunter2"))
    }

    @Test
    fun `a host with nothing kept asks rather than trying an empty password`() = runTest {
        assertThat(choose(stored = StoredPassword.Absent)).isEqualTo(PasswordChoice.Ask(AskReason.Absent))
    }

    @Test
    fun `a host whose kept password cannot be read asks rather than trying an empty password`() = runTest {
        assertThat(choose(stored = StoredPassword.Unreadable)).isEqualTo(PasswordChoice.Ask(AskReason.Unreadable))
    }

    @Test
    fun `a locked store is neither a password nor a question`() = runTest {
        assertThat(choose(stored = StoredPassword.Locked)).isEqualTo(PasswordChoice.Locked)
    }

    @Test
    fun `a host that asks every time never meets the lock, because it never reads the store`() = runTest {
        assertThat(choose(keeps = false, stored = StoredPassword.Locked)).isEqualTo(PasswordChoice.Ask(AskReason.AskEveryTime))
    }

    @Test
    fun `a password typed while the app is locked is still used, since nothing is read`() = runTest {
        assertThat(choose(typed = "typed", stored = StoredPassword.Locked)).isEqualTo(PasswordChoice.Use("typed"))
        assertThat(reads).isEqualTo(0)
    }

    @Test
    fun `a password lost to a changed screen lock asks, and says why`() = runTest {
        assertThat(choose(stored = StoredPassword.Lost)).isEqualTo(PasswordChoice.Ask(AskReason.Lost))
    }

    @Test
    fun `a kept password that is empty is never used`() = runTest {
        assertThat(choose(stored = StoredPassword.Present(""))).isEqualTo(PasswordChoice.Ask(AskReason.Absent))
    }

    @Test
    fun `a host that asks every time asks without reading what is kept`() = runTest {
        val choice = choose(keeps = false, stored = StoredPassword.Present("left-over"))

        assertThat(choice).isEqualTo(PasswordChoice.Ask(AskReason.AskEveryTime))
        assertThat(reads).isEqualTo(0)
    }

    @Test
    fun `a password just typed is used over what is kept, and for a host that asks every time`() = runTest {
        assertThat(choose(typed = "typed", stored = StoredPassword.Present("kept"))).isEqualTo(PasswordChoice.Use("typed"))
        assertThat(choose(keeps = false, typed = "typed")).isEqualTo(PasswordChoice.Use("typed"))
    }

    @Test
    fun `an empty typed password is not a password`() = runTest {
        assertThat(choose(typed = "", stored = StoredPassword.Absent)).isEqualTo(PasswordChoice.Ask(AskReason.Absent))
    }

    private val refused = ConnectionState.Disconnected(TransportError.Authentication())

    @Test
    fun `a typed password that signed in is kept`() {
        assertThat(afterConnect("typed", usedStored = false, ConnectionState.Connected)).isEqualTo(AfterConnect.Keep)
    }

    @Test
    fun `a typed password that was refused is not kept`() {
        assertThat(afterConnect("typed", usedStored = false, refused)).isEqualTo(AfterConnect.Nothing)
    }

    @Test
    fun `a stored password the server refused is forgotten`() {
        assertThat(afterConnect(null, usedStored = true, refused)).isEqualTo(AfterConnect.Forget)
    }

    @Test
    fun `a stored password is not forgotten for a failure that is not a refusal`() {
        val unreachable = ConnectionState.Disconnected(TransportError.NetworkUnreachable)

        assertThat(afterConnect(null, usedStored = true, unreachable)).isEqualTo(AfterConnect.Nothing)
        assertThat(afterConnect(null, usedStored = true, ConnectionState.Connected)).isEqualTo(AfterConnect.Nothing)
    }
}
