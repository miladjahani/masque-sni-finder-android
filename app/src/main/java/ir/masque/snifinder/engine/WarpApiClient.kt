package ir.masque.snifinder.engine

import ir.masque.snifinder.model.WarpMasqueAccount
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object WarpApiClient {

    private const val CF_API_BASE = "https://api.cloudflareclient.com/v0a4471"
    const val CF_CLIENT_VERSION = "a-6.35-4471"

    init {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(BouncyCastleProvider())
        }
    }

    fun registerMasqueAccount(deviceName: String = "MASQUE-Android", jwtToken: String? = null): WarpMasqueAccount {
        // 1. Generate X25519 key for initial WARP device registration
        val xGen = X25519KeyPairGenerator()
        xGen.init(X25519KeyGenerationParameters(SecureRandom()))
        val xPair = xGen.generateKeyPair()
        val wgPubB64 = Base64.getEncoder().encodeToString((xPair.public as X25519PublicKeyParameters).encoded)

        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.000'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val regBody = JSONObject().apply {
            put("key", wgPubB64)
            put("install_id", "")
            put("fcm_token", "")
            put("tos", fmt.format(Date()))
            put("model", "Android")
            put("serial_number", "")
            put("name", deviceName)
            put("locale", "en_US")
        }
        val extraHdrs = mutableMapOf<String, String>()
        if (!jwtToken.isNullOrBlank()) {
            extraHdrs["CF-Access-Jwt-Assertion"] = jwtToken.trim()
        }
        val regResp = httpJson("POST", "$CF_API_BASE/reg", regBody, extraHdrs)
        val deviceId = regResp.getString("id")
        val token = regResp.getString("token")
        val license = regResp.optJSONObject("account")?.optString("license", "") ?: ""

        // 2. Generate ECDSA P-256 keypair and enroll for MASQUE
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val ecPair = kpg.generateKeyPair()
        val privDerB64 = Base64.getEncoder().encodeToString(ecPair.private.encoded)
        val pubSpkiB64 = Base64.getEncoder().encodeToString(ecPair.public.encoded)

        val enrollBody = JSONObject().apply {
            put("key", pubSpkiB64)
            put("key_type", "secp256r1")
            put("tunnel_type", "masque")
        }
        val enrollResp = httpJson(
            method = "PATCH",
            urlStr = "$CF_API_BASE/reg/$deviceId",
            body = enrollBody,
            extraHeaders = mapOf("Authorization" to "Bearer $token"),
        )

        val cfg = enrollResp.optJSONObject("config") ?: regResp.optJSONObject("config") ?: JSONObject()
        val peers = cfg.optJSONArray("peers")
        val peer0 = if (peers != null && peers.length() > 0) peers.getJSONObject(0) else JSONObject()
        val ep = peer0.optJSONObject("endpoint") ?: JSONObject()
        val iface = cfg.optJSONObject("interface")?.optJSONObject("addresses") ?: JSONObject()

        val epV4 = stripPort(ep.optString("v4", "")).ifBlank { "162.159.198.1" }
        val epV6 = stripPort(ep.optString("v6", ""))
        var pubKeyPem = peer0.optString("public_key", "")
        if (pubKeyPem.isNotBlank() && !pubKeyPem.contains("BEGIN PUBLIC KEY")) {
            val wrapped = pubKeyPem.chunked(64).joinToString("\n")
            pubKeyPem = "-----BEGIN PUBLIC KEY-----\n$wrapped\n-----END PUBLIC KEY-----\n"
        }

        return WarpMasqueAccount(
            privateKeyB64 = privDerB64,
            endpointPubKeyPem = pubKeyPem,
            endpointV4 = epV4,
            endpointV6 = epV6,
            endpointH2V4 = "162.159.198.2",
            endpointH2V6 = "",
            ipv4 = iface.optString("v4", "172.16.0.2").ifBlank { "172.16.0.2" },
            ipv6 = iface.optString("v6", ""),
            deviceId = deviceId,
            accessToken = token,
            license = license,
        )
    }

    fun loadEcPrivateKey(privateKeyB64: String): PrivateKey {
        val der = Base64.getDecoder().decode(privateKeyB64)
        return KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
    }

    fun generateClientCertAndKeyPem(account: WarpMasqueAccount): Triple<X509Certificate, String, String> {
        val privKey = loadEcPrivateKey(account.privateKeyB64)
        val ecPriv = privKey as java.security.interfaces.ECPrivateKey
        // Derive public key via BouncyCastle curve math
        val bcSpec = org.bouncycastle.jce.ECNamedCurveTable.getParameterSpec("secp256r1")
        val q = bcSpec.g.multiply(ecPriv.s)
        val pubSpec = org.bouncycastle.jce.spec.ECPublicKeySpec(q, bcSpec)
        val pubKey = KeyFactory.getInstance("EC", BouncyCastleProvider()).generatePublic(pubSpec)

        val now = System.currentTimeMillis()
        val start = Date(now - 300_000L)
        val end = Date(now + 365L * 86_400_000L)
        val subject = X500Name("CN=warp-masque-android")
        val serial = BigInteger(64, SecureRandom()).abs()

        val builder = JcaX509v3CertificateBuilder(subject, serial, start, end, subject, pubKey)
        val signer = JcaContentSignerBuilder("SHA256withECDSA").build(privKey)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))

        val certPem = "-----BEGIN CERTIFICATE-----\n" +
            Base64.getEncoder().encodeToString(cert.encoded).chunked(64).joinToString("\n") +
            "\n-----END CERTIFICATE-----\n"
        val keyPem = "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getEncoder().encodeToString(privKey.encoded).chunked(64).joinToString("\n") +
            "\n-----END PRIVATE KEY-----\n"
        return Triple(cert, certPem, keyPem)
    }

    fun computeSpkiSha256(pemPublicKey: String): ByteArray? {
        if (pemPublicKey.isBlank()) return null
        val cleaned = pemPublicKey
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\s".toRegex(), "")
        if (cleaned.isBlank()) return null
        val der = Base64.getDecoder().decode(cleaned)
        // Validate SPKI
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        return MessageDigest.getInstance("SHA-256").digest(der)
    }

    fun computeSpkiSha256B64(pemPublicKey: String): String {
        val digest = computeSpkiSha256(pemPublicKey) ?: return ""
        return Base64.getEncoder().encodeToString(digest)
    }

    fun verifyPeerCertSpki(cert: X509Certificate, expectedSha256: ByteArray): Boolean {
        val spki = cert.publicKey.encoded
        val actual = MessageDigest.getInstance("SHA-256").digest(spki)
        return actual.contentEquals(expectedSha256)
    }

    fun buildMtlsSslContext(account: WarpMasqueAccount): SSLContext {
        val privKey = loadEcPrivateKey(account.privateKeyB64)
        val (cert, _, _) = generateClientCertAndKeyPem(account)

        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        ks.setKeyEntry("masque", privKey, CharArray(0), arrayOf(cert))

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, CharArray(0))

        // TrustManager allows custom SNI spoofing; we enforce strict SPKI SHA-256 pinning right after TLS handshake!
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })

        val ctx = SSLContext.getInstance("TLSv1.3")
        ctx.init(kmf.keyManagers, trustAll, SecureRandom())
        return ctx
    }

    private fun stripPort(raw: String): String {
        if (raw.isBlank()) return ""
        if (raw.startsWith("[")) {
            val idx = raw.indexOf(']')
            return if (idx > 1) raw.substring(1, idx) else raw
        }
        return if (raw.count { it == ':' } == 1) raw.substringBefore(':') else raw
    }

    private fun httpJson(
        method: String,
        urlStr: String,
        body: JSONObject,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", "okhttp/3.12.1")
            setRequestProperty("CF-Client-Version", CF_CLIENT_VERSION)
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                throw IllegalStateException("Cloudflare API HTTP $code: $text")
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
