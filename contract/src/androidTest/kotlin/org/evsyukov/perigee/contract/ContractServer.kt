package org.evsyukov.perigee.contract

import androidx.test.platform.app.InstrumentationRegistry
import java.net.URI
import org.junit.Assume.assumeTrue

/** The server under test, shared by every contract test in the run. */
internal object ContractServer {
    // The server allows five logins a minute, fewer than there are test cases.
    private var connected: BookOrbitServer? = null
    private const val CONTRACT_PORT = 3070
    private val DISPOSABLE_HOSTS = setOf("127.0.0.1", "localhost", "::1", "[::1]", "10.0.2.2")

    /** Only the disposable loopback/emulator contract server may receive the fixed test credentials. */
    fun requireDisposableOrigin(url: String) {
        val uri = try {
            URI(url)
        } catch (error: Exception) {
            throw IllegalArgumentException("not a disposable contract origin: $url", error)
        }
        val host = uri.host?.lowercase()
        val path = uri.path.orEmpty()
        val allowed = uri.scheme == "http" &&
            host in DISPOSABLE_HOSTS &&
            uri.port == CONTRACT_PORT &&
            uri.rawUserInfo == null &&
            uri.rawQuery == null &&
            uri.rawFragment == null &&
            (path.isEmpty() || path == "/" || path == "/api/v1")
        require(allowed) {
            "the contract tests only talk to the disposable server at http://127.0.0.1:3070 or http://10.0.2.2:3070: $url"
        }
    }

    /** Skips the calling test when no server URL was passed to the run. */
    @Synchronized
    fun connect(): BookOrbitServer {
        val url = InstrumentationRegistry.getArguments().getString("bookorbitUrl")
        assumeTrue("pass -Pandroid.testInstrumentationRunnerArguments.bookorbitUrl=…", url != null)
        val target = url!!
        requireDisposableOrigin(target)
        return connected ?: BookOrbitServer(target).also {
            it.login()
            it.ensureKoreaderCredentials()
            connected = it
        }
    }
}
