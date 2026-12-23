// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Polices téléchargées depuis Google Fonts, en graisses 400 et 700. */
object Fonts {
    val SUGGESTED = listOf("Cantarell", "Ubuntu", "Noto Sans", "Inter", "Roboto", "Open Sans", "Lato", "Source Sans 3", "Nunito", "IBM Plex Sans",
        "Fira Sans", "Atkinson Hyperlegible", "Lexend", "Merriweather", "Lora")

    fun file(dir: File, family: String, weight: Int) = File(File(dir, "fonts"), Mime.safeName(family) + "-$weight.ttf")
    fun installed(dir: File, family: String) = file(dir, family, 400).exists()

    suspend fun download(dir: File, family: String) = withContext(Dispatchers.IO) {
        val css = String(get("https://fonts.googleapis.com/css2?family=" + URLEncoder.encode(family.trim(), "UTF-8") + ":wght@400;700") ?: throw Exception("Police « $family » introuvable sur Google Fonts"))
        val urls = Regex("font-weight:\\s*(\\d+)[^}]*?url\\((https://fonts\\.gstatic\\.com/[^)]+)\\)").findAll(css).associate { it.groupValues[1].toInt() to it.groupValues[2] }
        val regular = urls[400] ?: throw Exception("Police « $family » introuvable sur Google Fonts")
        for ((w, u) in mapOf(700 to (urls[700] ?: regular), 400 to regular)) {
            val data = get(u) ?: throw Exception("Téléchargement interrompu")
            file(dir, family, w).apply { parentFile!!.mkdirs(); writeBytes(data) }
        }
    }

    private fun get(u: String): ByteArray? {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "Epistola") // un agent simple reçoit du TrueType, pas du WOFF
        return try { if (c.responseCode != 200) null else c.inputStream.use { it.readBytes() }.takeIf { it.size < 8 shl 20 } } finally { c.disconnect() }
    }
}
