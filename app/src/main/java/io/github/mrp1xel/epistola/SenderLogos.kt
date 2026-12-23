// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.graphics.*
import android.net.DnsResolver
import android.os.Build
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.*
import org.jsoup.Jsoup
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Logo de l'expéditeur : BIMI, puis icônes de son site. Seul son propre domaine est interrogé. */
class SenderLogos(private val dir: File, private val scope: CoroutineScope) {
    private val personal = ("gmail.com googlemail.com outlook.com outlook.fr hotmail.com hotmail.fr live.com live.fr msn.com yahoo.com yahoo.fr ymail.com icloud.com me.com " +
        "mac.com aol.com gmx.com gmx.fr gmx.de gmx.net web.de free.fr orange.fr wanadoo.fr sfr.fr neuf.fr laposte.net bbox.fr numericable.fr proton.me protonmail.com " +
        "pm.me tutanota.com tuta.io yandex.com yandex.ru mail.ru zoho.com ik.me etik.com ikmail.com skynet.be telenet.be bluewin.ch posteo.de mailbox.org fastmail.com").split(" ").toSet()
    private val running = ConcurrentHashMap<String, Deferred<Bitmap?>>()

    suspend fun load(address: String): Bitmap? {
        val d = HeaderTools.baseDomain(address.substringAfterLast('@')) ?: return null
        if (d in personal) return null
        return running.getOrPut(d) { scope.async(Dispatchers.IO) { cached(d) ?: if (missing(d)) null else find(d) } }.await()
    }

    private fun cached(d: String) = File(dir, "$d.png").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
    private fun missing(d: String) = File(dir, "$d.none").let { it.exists() && System.currentTimeMillis() - it.lastModified() < 7 * 86400_000L }

    private suspend fun find(d: String): Bitmap? {
        dir.mkdirs()
        val image = candidates(d).firstNotNullOfOrNullSuspend { url -> get(url)?.let { decode(it.second) } }
        if (image == null) { File(dir, "$d.none").apply { writeText(""); setLastModified(System.currentTimeMillis()) }; return null }
        val out = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            val k = 66f / maxOf(image.width, image.height); val w = image.width * k; val h = image.height * k
            drawBitmap(image, null, RectF(48 - w / 2, 48 - h / 2, 48 + w / 2, 48 + h / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        File(dir, "$d.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return out
    }

    private suspend fun <T, R> Sequence<suspend () -> List<T>>.firstNotNullOfOrNullSuspend(f: suspend (T) -> R?): R? {
        for (group in this) for (x in group()) f(x)?.let { return it }
        return null
    }

    private fun candidates(d: String): Sequence<suspend () -> List<String>> = sequenceOf(
        { listOfNotNull(bimi(d)) },
        { homeIcons(d) },
        { listOf("https://$d/apple-touch-icon.png", "https://www.$d/apple-touch-icon.png", "https://$d/favicon.ico") },
    )

    private fun homeIcons(d: String): List<String> {
        val (url, data) = get("https://$d/") ?: get("https://www.$d/") ?: return emptyList()
        return Jsoup.parse(String(data), url).select("link[rel~=(?i)icon]").map { l ->
            val href = l.absUrl("href")
            val size = if (href.contains(".svg")) 1000 else l.attr("sizes").substringBefore('x').toIntOrNull() ?: if (l.attr("rel").contains("apple", true)) 180 else 16
            href to size
        }.filter { it.first.startsWith("https://") }.sortedByDescending { it.second }.map { it.first }.take(4)
    }

    private fun get(address: String): Pair<String, ByteArray>? {
        try {
            var url = URL(address)
            repeat(5) {
                val c = url.openConnection() as HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 6000; c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                try {
                    if (c.responseCode in 300..399) { url = URL(url, c.getHeaderField("Location") ?: return null); if (url.protocol != "https") return null; return@repeat }
                    if (c.responseCode != 200) return null
                    val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16384)
                    c.inputStream.use { s -> while (out.size() < 512 * 1024) { val n = s.read(b); if (n < 0) break; out.write(b, 0, n) } }
                    return url.toString() to out.toByteArray()
                } finally { c.disconnect() }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun decode(b: ByteArray): Bitmap? = try {
        BitmapFactory.decodeByteArray(b, 0, b.size)?.takeIf { it.width >= 32 && it.height >= 32 } ?: if ("<svg" !in String(b)) null else {
            val svg = SVG.getFromString(String(b)); svg.documentWidth = 192f; svg.documentHeight = 192f
            Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also { svg.renderToCanvas(Canvas(it)) }
        }
    } catch (e: Throwable) { null }

    /** Enregistrement DNS TXT default._bimi.<domaine>, par le DNS de la tablette. */
    private suspend fun bimi(d: String): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val answer = withTimeoutOrNull(5000) {
            suspendCancellableCoroutine<ByteArray?> { k ->
                try {
                    DnsResolver.getInstance().rawQuery(null, "default._bimi.$d", DnsResolver.CLASS_IN, 16, DnsResolver.FLAG_EMPTY, { it.run() }, null,
                        object : DnsResolver.Callback<ByteArray> {
                            override fun onAnswer(a: ByteArray, rcode: Int) { if (k.isActive) k.resumeWith(Result.success(a)) }
                            override fun onError(e: DnsResolver.DnsException) { if (k.isActive) k.resumeWith(Result.success(null)) }
                        })
                } catch (e: Exception) { if (k.isActive) k.resumeWith(Result.success(null)) }
            }
        } ?: return null
        val txt = String(answer, Charsets.ISO_8859_1)
        if ("v=BIMI1" !in txt) return null
        return Regex("l=(https://[^;\\s\\p{Cntrl}\"]+)").find(txt)?.groupValues?.get(1)
    }
}
