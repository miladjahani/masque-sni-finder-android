package ir.masque.snifinder.engine

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Manages the 12,000+ offline SNI database (`assets/sni_10k.txt`),
 * user custom SNIs, and live online SNI list downloads (TXT, CSV, or Tranco ZIP).
 */
object SniRepository {

    const val PRESET_TRANCO_URL = "https://tranco-list.eu/top-1m.csv.zip"
    const val PRESET_IRAN_CDN_URL = "https://raw.githubusercontent.com/miladjahani/masque-sni-finder-android/main/app/src/main/assets/sni_10k.txt"

    private const val CACHE_FILE = "online_sni_pool.txt"

    fun loadAllSnis(context: Context, customSnis: List<String> = emptyList()): List<String> {
        val seen = LinkedHashSet<String>(13000)

        // 1. User custom SNIs first (highest priority)
        customSnis.forEach { addClean(seen, it) }

        // 2. Online downloaded pool if available
        val cache = File(context.filesDir, CACHE_FILE)
        if (cache.exists()) {
            runCatching {
                cache.forEachLine(Charsets.UTF_8) { addClean(seen, it) }
            }
        }

        // 3. Built-in 12,000+ offline SNI asset
        runCatching {
            context.assets.open("sni_10k.txt").use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).forEachLine { line ->
                    addClean(seen, line)
                }
            }
        }

        return seen.toList()
    }

    /**
     * Download an online SNI list (plain text, CSV `rank,domain`, or ZIP archive like Tranco)
     * and merge up to `maxCount` clean domains into the local persistent pool.
     */
    fun fetchOnlineSnis(context: Context, urlStr: String, maxCount: Int = 15000): Int {
        val conn = (URL(urlStr.trim()).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MasquePro-Android/3.0")
        }
        val fetched = LinkedHashSet<String>(maxCount)
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            val isZip = urlStr.lowercase().endsWith(".zip") ||
                (conn.contentType?.lowercase()?.contains("zip") == true)

            if (isZip) {
                ZipInputStream(BufferedInputStream(conn.inputStream)).use { zis ->
                    if (zis.nextEntry != null) {
                        val reader = BufferedReader(InputStreamReader(zis, Charsets.UTF_8))
                        var line: String? = reader.readLine()
                        while (line != null && fetched.size < maxCount) {
                            extractDomainFromLine(line)?.let { fetched.add(it) }
                            line = reader.readLine()
                        }
                    }
                }
            } else {
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null && fetched.size < maxCount) {
                        extractDomainFromLine(line)?.let { fetched.add(it) }
                        line = reader.readLine()
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        if (fetched.isEmpty()) {
            throw IllegalStateException("هیچ دامنه معتبری در لینک یافت نشد")
        }

        val cache = File(context.filesDir, CACHE_FILE)
        cache.writeText(fetched.joinToString("\n"), Charsets.UTF_8)
        return fetched.size
    }

    private fun extractDomainFromLine(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.startsWith("#")) return null
        val candidate = if (s.contains(",")) s.substringAfter(",").trim() else s
        val clean = candidate
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore("/")
            .substringBefore(":")
            .lowercase()
        if (clean.length in 4..253 && clean.contains('.') && !clean.contains(' ')) {
            return clean
        }
        return null
    }

    private fun addClean(target: LinkedHashSet<String>, raw: String) {
        extractDomainFromLine(raw)?.let { target.add(it) }
    }
}
