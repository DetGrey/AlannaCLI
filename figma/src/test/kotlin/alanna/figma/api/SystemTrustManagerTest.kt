package alanna.figma.api

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.io.path.absolutePathString
import kotlin.io.path.inputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Unit tests for [SystemTrustManager], using two self-signed certificates made with the JDK's `keytool`.
 *
 * Certificate A stands for Java's default store and certificate B for the operating system's store,
 * e.g. the root certificate an HTTPS-scanning antivirus installs in Windows (AL-001).
 */
class SystemTrustManagerTest {

    /**
     * Verifies that a chain is accepted when only the second store trusts it.
     */
    @Test
    fun `accepts a certificate that only the second store trusts`() {
        val manager = SystemTrustManager(listOf(trusting(certA), trusting(certB)))

        manager.checkServerTrusted(arrayOf(certB), AUTH_TYPE)
    }

    /**
     * Verifies that a chain no store trusts is rejected with the first store's error.
     */
    @Test
    fun `rejects a certificate that no store trusts`() {
        val manager = SystemTrustManager(listOf(trusting(certA)))

        assertFailsWith<CertificateException> { manager.checkServerTrusted(arrayOf(certB), AUTH_TYPE) }
    }

    /**
     * Verifies that the accepted issuers are the union of all stores.
     */
    @Test
    fun `accepted issuers combine all stores`() {
        val manager = SystemTrustManager(listOf(trusting(certA), trusting(certB)))

        assertEquals(setOf(certA, certB), manager.acceptedIssuers.toSet())
    }

    /**
     * Verifies that the system store is added next to Java's default store when it can be loaded.
     */
    @Test
    fun `create adds the system store to the default store`() {
        val manager = SystemTrustManager.create(osName = "Windows 11", loadSystemStore = { storeWith(certB) })

        assertEquals(2, manager.storeCount)
        manager.checkServerTrusted(arrayOf(certB), AUTH_TYPE)
    }

    /**
     * Verifies that a system store that cannot be loaded leaves Java's default store in use.
     */
    @Test
    fun `create falls back to the default store when the system store fails to load`() {
        val manager = SystemTrustManager.create(osName = "Windows 11", loadSystemStore = { error("no store") })

        assertEquals(1, manager.storeCount)
    }

    /**
     * Verifies the store type chosen for each operating system name.
     */
    @ParameterizedTest(name = "{0} uses ''{1}''")
    @CsvSource(
        "Windows 11, Windows-ROOT",
        "Windows Server 2022, Windows-ROOT",
        "Mac OS X, KeychainStore",
        "Linux, ''",
        "'', ''"
    )
    fun `systemStoreType maps operating systems`(osName: String, expected: String) {
        val type = SystemTrustManager.systemStoreType(osName)

        if (expected.isEmpty()) assertNull(type) else assertEquals(expected, type)
    }

    private companion object {
        const val AUTH_TYPE = "RSA"
        const val PASSWORD = "changeit"

        val workDir: Path by lazy { Files.createTempDirectory("alanna-trust-test").also { it.toFile().deleteOnExit() } }
        val certA: X509Certificate by lazy { selfSigned("a") }
        val certB: X509Certificate by lazy { selfSigned("b") }

        fun trusting(certificate: X509Certificate): X509ExtendedTrustManager =
            SystemTrustManager.trustManagerFor(storeWith(certificate))

        fun storeWith(certificate: X509Certificate): KeyStore =
            KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setCertificateEntry("root", certificate)
            }

        /**
         * Makes a self-signed root certificate with the `keytool` of the JDK that runs the tests.
         */
        fun selfSigned(alias: String): X509Certificate {
            val keyStorePath = workDir.resolve("$alias.p12")
            val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").absolutePathString()
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-alias", alias, "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=Alanna Test $alias", "-validity", "2", "-ext", "bc:c",
                "-storetype", "PKCS12", "-keystore", keyStorePath.absolutePathString(),
                "-storepass", PASSWORD, "-keypass", PASSWORD
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "keytool failed: $output" }
            keyStorePath.toFile().deleteOnExit()

            val keyStore = KeyStore.getInstance("PKCS12").apply {
                keyStorePath.inputStream().use { load(it, PASSWORD.toCharArray()) }
            }
            return keyStore.getCertificate(alias) as X509Certificate
        }
    }
}
