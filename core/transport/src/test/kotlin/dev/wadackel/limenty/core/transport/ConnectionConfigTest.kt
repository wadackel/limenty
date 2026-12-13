package dev.wadackel.limenty.core.transport

import org.junit.Assert.assertThrows
import org.junit.Test

class ConnectionConfigTest {
    private fun config(password: String) = ConnectionConfig(
        host = "devbox",
        username = "ada",
        password = password,
        initialColumns = 80,
        initialRows = 24,
    )

    @Test
    fun `a connection is never configured with an empty password`() {
        assertThrows(IllegalArgumentException::class.java) { config("") }
    }

    @Test
    fun `a copy cannot blank the password either`() {
        val configured = config("secret")

        assertThrows(IllegalArgumentException::class.java) { configured.copy(password = "") }
    }
}
