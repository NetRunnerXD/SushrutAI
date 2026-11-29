package ai.sushrut.ai

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * How the phone reaches the user's own SushrutAI server on the same Wi-Fi.
 *
 * - **https** (the launcher's LAN proxy, port 3443): its certificate is self-signed, so it is trusted only when its
 *   SHA-256 fingerprint matches the one the user confirmed in Settings (trust on first use). No pin yet → the
 *   connection fails with the fingerprint so Settings can show it for confirmation.
 * - **http**: allowed only to private / loopback addresses (home Wi-Fi), and shown as "not encrypted".
 */
object ServerConnection {
    sealed interface Check {
        data class Ok(val url: HttpUrl, val encrypted: Boolean) : Check
        data class Invalid(val why: String) : Check
    }

    fun parse(raw: String): Check {
        val text = raw.trim().let { if ("://" in it) it else "https://$it" }
        val url = text.toHttpUrlOrNull() ?: return Check.Invalid("not a web address")
        if (url.scheme == "https") return Check.Ok(url, true)
        return if (isPrivate(url.host)) Check.Ok(url, false)
        else Check.Invalid("http:// is only allowed for a computer on your home network; use https://")
    }

    /** 10/8, 172.16/12, 192.168/16, 169.254/16, loopback, fc00::/7 — literal addresses only (no DNS lookups). */
    fun isPrivate(host: String): Boolean {
        val literal = host.trim('[', ']')
        if (literal == "localhost") return true
        val looksLikeIp = literal.all { it.isDigit() || it == '.' } || ':' in literal
        if (!looksLikeIp) return false
        val a = runCatching { InetAddress.getByName(literal) }.getOrNull() ?: return false
        if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress) return true
        val b = a.address
        return b.size == 16 && (b[0].toInt() and 0xFE) == 0xFC
    }

    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    /** Thrown during the TLS handshake when the server's certificate is not the confirmed one. */
    class UnconfirmedCertificate(val fingerprint: String) : CertificateException("Server certificate not confirmed: $fingerprint")

    /**
     * A public server (Render, a domain) is checked like any website: the phone's trusted certificate authorities
     * and the host name. A computer on the home network has a self-signed certificate, so it is trusted only by
     * the fingerprint the person confirmed ([pin]).
     */
    fun client(pin: String, readTimeoutSec: Long = 120, host: String? = null): OkHttpClient {
        if (host != null && !isPrivate(host)) {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)   // a free server may be waking up
                .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
                .build()
        }
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val fp = fingerprint(chain.first())
                if (pin.isEmpty() || !fp.equals(pin, ignoreCase = true)) throw UnconfirmedCertificate(fp)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trust)
            // The pinned certificate itself is the identity check (a LAN IP may change); hostname is not used
            .hostnameVerifier { _, _ -> pin.isNotEmpty() }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .build()
    }

    /** Walks an exception's causes for a certificate the user has not confirmed yet. */
    fun unconfirmedFingerprint(t: Throwable?): String? {
        var e = t
        while (e != null) { if (e is UnconfirmedCertificate) return e.fingerprint; e = e.cause }
        return null
    }
}
