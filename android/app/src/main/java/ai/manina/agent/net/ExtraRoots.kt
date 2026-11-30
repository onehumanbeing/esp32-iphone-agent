// Android 6 ignores res/xml/network_security_config.xml (API 24+), so on it the same public roots are added in code:
// the system store plus res/raw/*.pem, set as the default for HttpsURLConnection. Android 7+ uses the XML.
package ai.manina.agent.net

import android.content.Context
import android.os.Build
import android.util.Log
import ai.manina.agent.R
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

object ExtraRoots {
    private val ROOTS = intArrayOf(
        R.raw.isrg_root_x1, R.raw.isrg_root_x2, R.raw.gts_root_r1, R.raw.gts_root_r2, R.raw.gts_root_r3, R.raw.gts_root_r4,
    )

    fun install(context: Context) {
        if (Build.VERSION.SDK_INT >= 24) return
        try {
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            val system = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
            for (alias in system.aliases()) store.setCertificateEntry(alias, system.getCertificate(alias))
            val cf = CertificateFactory.getInstance("X.509")
            for (id in ROOTS) context.resources.openRawResource(id).use {
                val cert = cf.generateCertificate(it) as X509Certificate
                store.setCertificateEntry("manina-extra-$id", cert)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
        } catch (e: Exception) {
            Log.w("Manina", "extra roots not installed", e) // the system store still works for most hosts
        }
    }
}
