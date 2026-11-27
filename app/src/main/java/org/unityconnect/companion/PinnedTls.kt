package org.unityconnect.companion

import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

internal object PinnedTls {
 fun context(fingerprint: String): SSLContext = context(setOf(fingerprint))
 fun context(fingerprints: Set<String>): SSLContext {
  require(fingerprints.size in 1..2)
  val pins = fingerprints.map { Protocol.unhex(it).also { pin -> require(pin.size == 32) { "Enter the verified desktop fingerprint" } } }
  val trust = object : X509TrustManager {
   override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
   override fun checkClientTrusted(chain: Array<X509Certificate>, auth: String) { error("Not a server") }
   override fun checkServerTrusted(chain: Array<X509Certificate>, auth: String) {
    require(chain.isNotEmpty()); chain[0].checkValidity()
    val received = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
    check(pins.any { MessageDigest.isEqual(received, it) }) {
     "Desktop TLS identity changed. Verify and pair again."
    }
   }
  }
  return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), null) }
 }
 fun fingerprint(certificate: java.security.cert.Certificate): String = Protocol.hex(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))
}
