// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

/** Lecture des en-têtes : désabonnement, authentification, domaines. */
object HeaderTools {
    /** Adresse de désabonnement : un lien web de préférence, sinon un mailto. */
    fun unsubscribe(header: String?): String? {
        val uris = Regex("<\\s*([^>]+?)\\s*>").findAll(header ?: return null).map { it.groupValues[1].replace(Regex("\\s"), "") }.toList()
        return uris.firstOrNull { it.startsWith("https://", true) } ?: uris.firstOrNull { it.startsWith("http://", true) }
            ?: uris.firstOrNull { it.startsWith("mailto:", true) }
    }

    private fun clean(h: String): String {
        var s = h
        while (true) { val n = s.replace(Regex("\\([^()]*\\)"), " "); if (n == s) return s; s = n }
    }

    /** « DKIM : pass · SPF : pass · DMARC : pass » */
    fun authSummary(headers: List<String>): String {
        val all = headers.joinToString(";") { clean(it) }
        return listOf("dkim", "spf", "dmarc", "arc").mapNotNull { m ->
            Regex("\\b$m=(\\w+)", RegexOption.IGNORE_CASE).find(all)?.let { "${m.uppercase()} : ${it.groupValues[1].lowercase()}" }
        }.joinToString(" · ")
    }

    fun authenticated(headers: List<String>, from: String): Boolean {
        val domain = baseDomain(from.substringAfterLast('@')) ?: return false
        val parts = headers.flatMap { clean(it).split(";") }.map { it.trim().lowercase() }
        fun same(p: String, prop: String): Boolean =
            Regex("$prop=@?([^\\s;]+)").find(p)?.let { baseDomain(it.groupValues[1].substringAfterLast('@')) == domain } == true
        return parts.any { it.startsWith("dmarc=pass") && same(it, "header\\.from") } ||
            parts.any { it.startsWith("dkim=pass") && (same(it, "header\\.d") || same(it, "header\\.i")) }
    }

    /** Le domaine demande lui-même d'écarter cet email : c'est sans doute une adresse imitée. */
    fun forged(headers: List<String>): Boolean = headers.any { h ->
        Regex("\\bdmarc=fail\\b[^;]*?\\b(p|action)=(quarantine|reject|oreject)\\b", RegexOption.IGNORE_CASE).containsMatchIn(h.replace(Regex("\\s+"), " "))
    }

    private val secondLevel = setOf("co", "com", "org", "net", "gov", "gouv", "ac", "edu", "asso", "or", "ne", "go", "gob", "nom", "ltd", "plc", "me", "tm")
    fun baseDomain(d: String): String? {
        val p = d.trim().trim('.').lowercase().split(".")
        if (p.size < 2 || p.any { it.isEmpty() || !it.all { c -> c.isLetterOrDigit() || c == '-' } }) return null
        return p.takeLast(if (p.size > 2 && p.last().length == 2 && p[p.size - 2] in secondLevel) 3 else 2).joinToString(".")
    }
}

sealed interface MediaLink {
    val url: String
    val embed: String
    data class Video(override val url: String, val id: String, val start: Int) : MediaLink {
        override val embed get() = "https://www.youtube-nocookie.com/embed/$id?rel=0" + if (start > 0) "&start=$start" else ""
    }
    data class Map(override val url: String, val query: String, val zoom: Int?) : MediaLink {
        override val embed get() = "https://maps.google.com/maps?q=" + java.net.URLEncoder.encode(query, "UTF-8") + (zoom?.let { "&z=$it" } ?: "") + "&output=embed"
    }
}

/** Liens YouTube et Google Maps présents dans un email. */
object MediaLinks {
    private val url = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)

    fun find(body: String): List<MediaLink> = url.findAll(body)
        .mapNotNull { classify(it.value.replace("&amp;", "&").trimEnd('.', ',', ';', ':', '!', '?', ')', ']')) }
        .distinctBy { it.embed }.take(3).toList()

    private fun seconds(t: String): Int = t.toIntOrNull()
        ?: Regex("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?").matchEntire(t)?.groupValues?.drop(1)
            ?.fold(0) { a, v -> a * 60 + (v.toIntOrNull() ?: 0) } ?: 0

    fun classify(link: String): MediaLink? {
        val m = Regex("https?://([^/?#]+)([^?#]*)(?:\\?([^#]*))?.*", RegexOption.IGNORE_CASE).matchEntire(link) ?: return null
        val host = m.groupValues[1].lowercase().removePrefix("www.")
        val path = m.groupValues[2]
        val params = m.groupValues[3].split("&").filter { "=" in it }.associate {
            it.substringBefore("=") to (try { java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8") } catch (e: Exception) { "" })
        }
        if (host in setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com", "youtu.be")) {
            val id = when {
                host == "youtu.be" -> path.trim('/')
                path == "/watch" -> params["v"]
                else -> Regex("/(?:shorts|embed|live|v)/([^/]+).*").matchEntire(path)?.groupValues?.get(1)
            } ?: return null
            if (!Regex("[\\w-]{11}").matches(id)) return null
            return MediaLink.Video(link, id, seconds(params["t"] ?: params["start"] ?: ""))
        }
        val maps = host.startsWith("maps.google.") || (Regex("google\\.[a-z.]+").matches(host) && path.startsWith("/maps"))
        if (!maps || path.startsWith("/maps/dir")) return null
        val at = Regex("/@(-?[\\d.]+),(-?[\\d.]+),([\\d.]+)z").find(path)
        val zoom = at?.groupValues?.get(3)?.toDoubleOrNull()?.toInt()
        val place = Regex("/maps/(?:place|search)/([^/@]+)").find(path)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        val q = params["q"] ?: params["query"] ?: place ?: at?.let { "${it.groupValues[1]},${it.groupValues[2]}" } ?: return null
        return MediaLink.Map(link, q, zoom)
    }
}
