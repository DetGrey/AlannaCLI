package alanna.design.net

import alanna.design.net.SystemTrustManager.Companion.create
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Trust manager that accepts a certificate chain when at least one of its delegates trusts it.
 *
 * Alanna combines Java's own certificate store (`cacerts`) with the operating system's store.
 * Antivirus and proxy software that scans HTTPS replaces a remote API's certificate with one
 * signed by its own root certificate. The operating system trusts that root, but `cacerts` does
 * not, so Java alone rejects the connection with "PKIX path building failed". With both stores,
 * Alanna trusts the same certificates as the browser and `curl` on that machine, and no more.
 *
 * Delegates are tried in order. The first one that accepts the chain wins. If none does, the
 * first delegate's error is thrown, with the others added as suppressed exceptions.
 *
 * @property delegates The trust managers to try, normally Java's default first and the system store second.
 */
class SystemTrustManager(
    private val delegates: List<X509ExtendedTrustManager>
) : X509ExtendedTrustManager() {

    init {
        require(delegates.isNotEmpty()) { "SystemTrustManager needs at least one delegate." }
    }

    /** Number of certificate stores in use; 1 means only Java's default store could be loaded. */
    val storeCount: Int get() = delegates.size

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        firstAccepting { it.checkServerTrusted(chain, authType) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
        firstAccepting { it.checkServerTrusted(chain, authType, socket) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
        firstAccepting { it.checkServerTrusted(chain, authType, engine) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        firstAccepting { it.checkClientTrusted(chain, authType) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
        firstAccepting { it.checkClientTrusted(chain, authType, socket) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
        firstAccepting { it.checkClientTrusted(chain, authType, engine) }

    /** Returns the issuers of every delegate, without duplicates. */
    override fun getAcceptedIssuers(): Array<X509Certificate> =
        delegates.flatMap { it.acceptedIssuers.asList() }.distinct().toTypedArray()

    /**
     * Runs [check] on each delegate until one returns without an error.
     *
     * @throws CertificateException The first delegate's error when no delegate accepts the chain.
     */
    private fun firstAccepting(check: (X509ExtendedTrustManager) -> Unit) {
        var firstError: CertificateException? = null
        for (delegate in delegates) {
            try {
                check(delegate)
                return
            } catch (e: CertificateException) {
                firstError?.addSuppressed(e) ?: run { firstError = e }
            }
        }
        throw checkNotNull(firstError)
    }

    companion object {
        /**
         * Name of the operating system's certificate store for [osName], or null when Java has no
         * provider for it. Windows uses `Windows-ROOT` and macOS uses `KeychainStore`. Linux has no
         * such provider, so only Java's own store is used there.
         *
         * @param osName The value of the `os.name` system property, e.g. "Windows 11" or "Mac OS X".
         */
        fun systemStoreType(osName: String): String? {
            val name = osName.lowercase(Locale.ROOT)
            return when {
                name.startsWith("windows") -> "Windows-ROOT"
                name.startsWith("mac") -> "KeychainStore"
                else -> null
            }
        }

        /**
         * Builds a trust manager from Java's default store plus the operating system's store.
         *
         * If the system store cannot be loaded, only Java's default store is used, so Alanna behaves
         * as it did before this change instead of failing.
         *
         * @param osName The operating system name; defaults to the `os.name` system property.
         * @param loadSystemStore Loads a key store by type. Tests replace it to simulate a missing store.
         * @return A trust manager with one or two certificate stores.
         */
        fun create(
            osName: String = System.getProperty("os.name").orEmpty(),
            loadSystemStore: (String) -> KeyStore = ::loadKeyStore
        ): SystemTrustManager {
            // null makes the factory use Java's default store (cacerts, or what javax.net.ssl.trustStore names).
            val delegates = mutableListOf(trustManagerFor(null))
            systemStoreType(osName)?.let { type ->
                try {
                    delegates += trustManagerFor(loadSystemStore(type))
                } catch (_: Exception) {
                    // The system store is optional; Java's default store still works on its own.
                }
            }
            return SystemTrustManager(delegates)
        }

        /**
         * Builds a TLS [SSLContext] that uses [create] to check server certificates.
         *
         * @return The context, or null if it cannot be built; the caller then keeps Java's default context.
         */
        fun sslContextOrNull(): SSLContext? = try {
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(create()), null) }
        } catch (_: Exception) {
            null
        }

        /**
         * Returns the X509 trust manager that a [TrustManagerFactory] builds for [keyStore].
         *
         * @param keyStore The store to trust, or null for Java's default store.
         */
        internal fun trustManagerFor(keyStore: KeyStore?): X509ExtendedTrustManager {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(keyStore)
            return factory.trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()
        }

        private fun loadKeyStore(type: String): KeyStore =
            KeyStore.getInstance(type).apply { load(null, null) }
    }
}
