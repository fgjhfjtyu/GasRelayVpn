package com.hosein.gasvpn

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.*
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.*
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.*

/** Local CA that signs per-host certificates so the app can read HTTPS requests and hand them to the relay. */
class CertManager(private val dir: File) {
    private val caCert: X509Certificate
    private val caKey: PrivateKey
    private val leafKp: KeyPair by lazy { newKeyPair() }
    private val cache = ConcurrentHashMap<String, SSLSocketFactory>()
    private val pass = "x".toCharArray()

    val caDer: ByteArray get() = caCert.encoded

    init {
        dir.mkdirs()
        val fc = File(dir, "ca.crt"); val fk = File(dir, "ca.key")
        if (fc.exists() && fk.exists()) {
            caCert = CertificateFactory.getInstance("X.509").generateCertificate(fc.inputStream()) as X509Certificate
            caKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(fk.readBytes()))
        } else {
            val kp = newKeyPair()
            val name = X500Name("CN=GAS Relay Local CA,O=GasRelayVpn")
            val now = System.currentTimeMillis()
            val b = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), Date(now - 86400000L),
                Date(now + 3650L * 86400000L), name, kp.public)
            b.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            b.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
            caCert = JcaX509CertificateConverter().getCertificate(b.build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private)))
            caKey = kp.private
            fc.writeBytes(caCert.encoded); fk.writeBytes(caKey.encoded)
        }
    }

    private fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun factory(host: String): SSLSocketFactory = cache.getOrPut(host) {
        val now = System.currentTimeMillis()
        val b = JcaX509v3CertificateBuilder(X500Name(caCert.subjectX500Principal.name), BigInteger.valueOf(now xor host.hashCode().toLong()),
            Date(now - 86400000L), Date(now + 365L * 86400000L), X500Name("CN=$host"), leafKp.public)
        val isIp = host.all { it.isDigit() || it == '.' }
        b.addExtension(Extension.subjectAlternativeName, false,
            GeneralNames(GeneralName(if (isIp) GeneralName.iPAddress else GeneralName.dNSName, host)))
        b.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
        val leaf = JcaX509CertificateConverter().getCertificate(b.build(JcaContentSignerBuilder("SHA256withRSA").build(caKey)))
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("k", leafKp.private, pass, arrayOf(leaf, caCert))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, pass) }
        SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }.socketFactory
    }

    fun wrap(sock: Socket, host: String): SSLSocket {
        val s = factory(host).createSocket(sock, host, sock.port, true) as SSLSocket
        s.useClientMode = false
        s.startHandshake()
        return s
    }
}
