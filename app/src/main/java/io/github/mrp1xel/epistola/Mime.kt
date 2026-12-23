// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.util.Base64
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Safelist
import java.io.File
import java.io.InputStream
import java.util.Date
import java.util.Properties
import javax.activation.DataHandler
import javax.activation.FileDataSource
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.*
import javax.mail.util.ByteArrayDataSource

class Attachment(val index: Int, val name: String, val type: String, val size: Int)

class ParsedMail(
    val html: String?, val text: String, val attachments: List<Attachment>, val rawHeaders: String,
    val unsubscribe: String?, val auth: List<String>, val returnPath: String?, val messageId: String?, val mailer: String?,
    val replyTo: String, val to: String, val cc: String, val bcc: String, val references: String, val inReplyTo: String?,
) {
    val hasRemoteImages by lazy {
        html != null && (Regex("<(img|input)[^>]+src\\s*=\\s*[\"']?\\s*(https?:)?//", RegexOption.IGNORE_CASE).containsMatchIn(html) ||
            Regex("url\\(\\s*[\"']?https?://", RegexOption.IGNORE_CASE).containsMatchIn(html) || Regex("background\\s*=\\s*[\"']?https?://", RegexOption.IGNORE_CASE).containsMatchIn(html))
    }
}

/** Un message prêt à partir. */
class Outgoing(
    val account: Account, val to: String, val cc: String, val bcc: String, val subject: String, val html: String,
    val attachments: List<OutFile>, val inReplyTo: String?, val references: String,
)
class OutFile(val name: String, val type: String, val file: File)

object Mime {
    val session: Session = Session.getInstance(Properties().apply {
        put("mail.mime.address.strict", "false"); put("mail.mime.decodetext.strict", "false")
    })
    init {
        System.setProperty("mail.mime.multipart.ignoreexistingboundaryparameter", "false")
        System.setProperty("mail.mime.base64.ignoreerrors", "true")
        System.setProperty("mail.mime.ignoreunknownencoding", "true")
        System.setProperty("mail.mime.decodefilename", "true")
        System.setProperty("mail.mime.parameters.strict", "false")
        System.setProperty("mail.mime.multipart.allowempty", "true")
    }

    fun decode(s: String?): String = try { MimeUtility.decodeText(MimeUtility.unfold(s ?: "")) } catch (e: Exception) { s ?: "" }
    fun name(p: Part): String? = try { decode(p.fileName).ifBlank { null } } catch (e: Exception) { null }

    fun addresses(a: Array<out javax.mail.Address>?): String = a.orEmpty().joinToString(", ") {
        (it as? InternetAddress)?.let { i -> if (i.personal.isNullOrBlank()) i.address ?: "" else "${quote(decode(i.personal))} <${i.address}>" } ?: it.toString()
    }
    private fun quote(n: String) = if (n.any { it in ",;<>@\"" }) "\"" + n.replace("\"", "") + "\"" else n

    fun textOf(p: Part): String = try {
        when (val c = p.content) { is String -> c; is InputStream -> c.use { String(it.readBytes()) }; else -> "" }
    } catch (e: Exception) {
        try { String(p.inputStream.use { it.readBytes() }, Charsets.ISO_8859_1) } catch (e: Exception) { "" }
    }

    fun isAttachment(p: Part): Boolean {
        val disp = try { p.disposition } catch (e: Exception) { null }
        if (Part.ATTACHMENT.equals(disp, true)) return true
        if (p.isMimeType("text/plain") || p.isMimeType("text/html")) return name(p) != null && Part.INLINE != disp
        if (p.isMimeType("image/*") && (p as? MimePart)?.contentID != null) return false
        return !p.isMimeType("multipart/*")
    }

    /** Noms des pièces jointes, d'après la structure seule : rien n'est téléchargé. */
    fun attachmentNames(p: Part, depth: Int = 0): List<String> = try {
        when {
            depth > 8 -> emptyList()
            p.isMimeType("multipart/*") -> (p.content as Multipart).let { m -> (0 until m.count).flatMap { attachmentNames(m.getBodyPart(it), depth + 1) } }
            isAttachment(p) -> listOf(name(p) ?: "pièce jointe")
            else -> emptyList()
        }
    } catch (e: Exception) { emptyList() }

    /** Première partie lisible, texte de préférence. */
    fun textPart(p: Part, depth: Int = 0): Part? = when {
        depth > 8 -> null
        p.isMimeType("multipart/*") -> {
            val m = p.content as Multipart
            val parts = (0 until m.count).mapNotNull { textPart(m.getBodyPart(it), depth + 1) }
            parts.firstOrNull { it.isMimeType("text/plain") } ?: parts.firstOrNull()
        }
        (p.isMimeType("text/plain") || p.isMimeType("text/html")) && !isAttachment(p) -> p
        else -> null
    }

    fun parse(file: File): ParsedMail = file.inputStream().buffered().use { parse(MimeMessage(session, it)) }

    fun parse(m: MimeMessage): ParsedMail {
        val html = StringBuilder(); val text = StringBuilder()
        val atts = mutableListOf<Attachment>()
        val cids = HashMap<String, Pair<String, ByteArray>>()
        walk(m) { i, p ->
            val cid = (p as? MimePart)?.contentID?.trim('<', '>', ' ')
            when {
                isAttachment(p) -> atts += Attachment(i, name(p) ?: "piece-jointe-$i", type(p), p.size)
                p.isMimeType("text/html") -> html.append(textOf(p))
                p.isMimeType("text/plain") -> text.append(textOf(p))
                cid != null -> try { cids[cid] = type(p) to p.inputStream.use { it.readBytes() } } catch (_: Exception) {}
            }
        }
        var h = html.toString().ifBlank { null }
        for ((cid, v) in cids) {
            val url = "data:${v.first};base64," + Base64.encodeToString(v.second, Base64.NO_WRAP)
            h = h?.replace("cid:$cid", url)?.replace("cid:" + java.net.URLEncoder.encode(cid, "UTF-8"), url)
        }
        fun hd(n: String) = try { m.getHeader(n)?.firstOrNull()?.let(::decode) } catch (e: Exception) { null }
        fun ad(f: () -> Array<out javax.mail.Address>?) = try { addresses(f()) } catch (e: Exception) { "" }
        return ParsedMail(h, text.toString().ifBlank { h?.let(::toText) ?: "" }, atts,
            m.allHeaderLines.toList().joinToString("\n"), HeaderTools.unsubscribe(hd("List-Unsubscribe")),
            m.getHeader("Authentication-Results")?.toList().orEmpty().map { MimeUtility.unfold(it) },
            hd("Return-Path"), hd("Message-ID"), hd("X-Mailer") ?: hd("User-Agent"),
            ad { m.replyTo }, ad { m.getRecipients(Message.RecipientType.TO) }, ad { m.getRecipients(Message.RecipientType.CC) },
            ad { m.getRecipients(Message.RecipientType.BCC) }, hd("References") ?: "", hd("In-Reply-To"))
    }

    private fun type(p: Part) = (p.contentType ?: "").substringBefore(';').trim().lowercase().ifBlank { "application/octet-stream" }

    private fun walk(root: Part, visit: (Int, Part) -> Unit) {
        var n = 0
        fun go(p: Part, depth: Int) {
            val multi = if (p.isMimeType("multipart/*")) try { p.content as? Multipart } catch (e: Exception) { null } else null
            if (multi != null && depth < 12) for (i in 0 until (try { multi.count } catch (e: Exception) { 0 })) go(multi.getBodyPart(i), depth + 1)
            else visit(n++, p)
        }
        go(root, 0)
    }

    fun extract(eml: File, index: Int, dir: File): File {
        var out: File? = null
        eml.inputStream().buffered().use { s ->
            walk(MimeMessage(session, s)) { i, p ->
                if (i == index) {
                    val f = File(dir, safeName(name(p) ?: "piece-jointe-$i")); dir.mkdirs()
                    p.inputStream.use { a -> f.outputStream().use { a.copyTo(it) } }; out = f
                }
            }
        }
        return out ?: error("Pièce jointe introuvable")
    }

    fun safeName(n: String) = n.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').takeLast(120).ifBlank { "fichier" }

    fun toText(html: String): String {
        val d = Jsoup.parse(html); d.select("script,style,head,title").remove()
        d.select("br").append("\\n"); d.select("p,div,tr,li,h1,h2,h3,h4,blockquote").prepend("\\n")
        return d.text().replace("\\n", "\n").lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    fun previewOf(text: String): String = text.lineSequence().filterNot { it.trimStart().startsWith(">") }.joinToString(" ")
        .replace(Regex("https?://\\S+"), "").replace(Regex("[\\s\\u00AD\\u034F\\u200B-\\u200F\\u2060\\uFEFF]+"), " ").trim().take(240).ifBlank { " " }

    private val safe: Safelist = Safelist.relaxed().addTags("hr", "font", "center", "s", "del", "ins", "details", "summary")
        .addAttributes(":all", "style", "align", "valign", "bgcolor", "color", "dir", "width", "height")
        .addAttributes("font", "face", "size", "color").addAttributes("table", "cellpadding", "cellspacing", "border", "background")
        .addAttributes("td", "background").addProtocols("img", "src", "data", "cid", "http", "https").addProtocols("a", "href", "tel")

    /** Corps d'un email sans script ni cadre, pour le citer dans une réponse. */
    fun sanitize(html: String): String = Jsoup.clean(html, "", safe, Document.OutputSettings().prettyPrint(false))

    /** Texte brut en HTML : liens cliquables, citations repliées. */
    fun plainToHtml(text: String): String {
        val out = StringBuilder(); val quote = StringBuilder()
        fun line(l: String) = android.text.TextUtils.htmlEncode(l).replace(Regex("(https?://[^\\s<]+?)(?=[.,;:!?)]*(\\s|$))")) { "<a href=\"${it.value}\">${it.value}</a>" }
        fun flush() { if (quote.isNotBlank()) out.append("<details><summary>Texte cité</summary><blockquote>$quote</blockquote></details>"); quote.clear() }
        for (l in text.trimEnd().lines()) {
            if (l.startsWith(">")) quote.append(line(l.removePrefix(">").trimStart())).append("<br>")
            else { flush(); out.append(line(l)).append("<br>") }
        }
        flush(); return "<div style=\"white-space:pre-wrap;overflow-wrap:anywhere\">$out</div>"
    }

    fun build(o: Outgoing): MimeMessage {
        val domain = o.account.email.substringAfter('@', "localhost")
        val id = "<${java.util.UUID.randomUUID()}@$domain>"
        val m = object : MimeMessage(session) { override fun updateMessageID() { setHeader("Message-ID", id) } }
        m.setFrom(InternetAddress(o.account.email, o.account.sender.ifBlank { null }, "UTF-8"))
        fun set(t: Message.RecipientType, s: String) { if (s.isNotBlank()) m.setRecipients(t, parseAddresses(s)) }
        set(Message.RecipientType.TO, o.to); set(Message.RecipientType.CC, o.cc); set(Message.RecipientType.BCC, o.bcc)
        m.setSubject(o.subject, "UTF-8"); m.sentDate = Date(); m.setHeader("User-Agent", "Epistola")
        o.inReplyTo?.let { m.setHeader("In-Reply-To", it) }
        listOfNotNull(o.references.ifBlank { null }, o.inReplyTo).joinToString(" ").split(Regex("\\s+")).filter { it.isNotBlank() }.distinct()
            .takeIf { it.isNotEmpty() }?.let { m.setHeader("References", it.joinToString("\r\n ")) }

        // Les images intégrées repartent en parties liées : beaucoup de logiciels ignorent les adresses data:
        val doc = Jsoup.parseBodyFragment(o.html).apply { outputSettings().prettyPrint(false); select("script").remove() }
        val images = mutableListOf<MimeBodyPart>()
        for (img in doc.select("img[src^=data:]")) {
            val src = img.attr("src"); val type = src.substringAfter("data:").substringBefore(";")
            val data = try { Base64.decode(src.substringAfter("base64,", ""), Base64.DEFAULT) } catch (e: Exception) { continue }
            val cid = "img${images.size}.${id.trim('<', '>')}"
            images += MimeBodyPart().apply { dataHandler = DataHandler(ByteArrayDataSource(data, type)); contentID = "<$cid>"; disposition = Part.INLINE }
            img.attr("src", "cid:$cid")
        }
        val html = "<html><head><meta charset=\"utf-8\"></head><body>${doc.body().html()}</body></html>"
        fun wrap(mp: MimeMultipart) = MimeBodyPart().apply { setContent(mp) }
        val htmlPart = MimeBodyPart().apply { setContent(html, "text/html; charset=utf-8") }
        val alt = MimeMultipart("alternative").apply {
            addBodyPart(MimeBodyPart().apply { setText(plainReply(doc.body()), "UTF-8") })
            addBodyPart(if (images.isEmpty()) htmlPart else wrap(MimeMultipart("related").apply { addBodyPart(htmlPart); images.forEach { addBodyPart(it) } }))
        }
        if (o.attachments.isEmpty()) m.setContent(alt)
        else m.setContent(MimeMultipart("mixed").apply {
            addBodyPart(wrap(alt))
            for (a in o.attachments) addBodyPart(MimeBodyPart().apply {
                dataHandler = DataHandler(object : FileDataSource(a.file) { override fun getContentType() = a.type })
                fileName = MimeUtility.encodeText(a.name, "UTF-8", null); disposition = Part.ATTACHMENT
                // En base64, un fichier texte garde ses fins de ligne ; interdit pour les emails joints (RFC 2046)
                if (!a.type.startsWith("message/", true)) setHeader("Content-Transfer-Encoding", "base64")
            })
        })
        m.saveChanges(); return m
    }

    private fun plainReply(body: Element): String {
        val b = body.clone()
        for (q in b.children().select("blockquote").filter { it.parents().none { p -> p.tagName() == "blockquote" } })
            q.replaceWith(Element("div").apply { toText(q.html()).lines().forEach { appendElement("div").text("> $it") } })
        return toText(b.html())
    }

    fun parseAddresses(s: String): Array<out InternetAddress> =
        InternetAddress.parse(s.replace(';', ',').trim().trim(',').trim(), true).onEach { require(it.address.contains('@') && !it.address.endsWith("@")) { it.address } }
}
