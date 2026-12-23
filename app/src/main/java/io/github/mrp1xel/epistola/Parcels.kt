// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import java.text.Normalizer
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Où en est un colis. L'ordre compte : un colis ne revient jamais à une étape précédente. */
enum class Step(val label: String, val reached: Int) {
    /** Pas une étape : une nouvelle date de livraison, par exemple. */
    UPDATED("Mise à jour", 0), ORDERED("Commandé", 1), SHIPPED("Expédié", 2), OUT_FOR_DELIVERY("En livraison", 3),
    /** En attente dans un relais ou une consigne. */
    READY_FOR_PICKUP("À retirer", 3), DELIVERED("Livré", 4), CANCELLED("Annulé", 0);

    val final get() = this == DELIVERED || this == CANCELLED
}

private fun dayOf(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()

/** Ce qu'un email dit d'un colis. L'expéditeur et l'objet suffisent à le reconnaître ; [readBody] complète avec le numéro et la date. */
class ParcelNotice private constructor(private val sender: Sender, val step: Step, subject: String, val received: Long) {
    private class Sender(val name: String, vararg val domains: String)

    val carrier get() = sender.name
    var reference: String? = null; private set
    var product: String? = null; private set
    var otherProducts = false; private set
    var expected: LocalDate? = null; private set
    var delayed = false; private set

    init {
        product = quoted.find(subject)?.groupValues?.get(1)?.replace(trailingDots, "")?.ifBlank { null }
        val f = subject.fold()
        otherProducts = others.containsMatchIn(f)
        delayed = late.containsMatchIn(f)
        reference = findReference(f)
        expected = findExpected(f)
    }

    fun readBody(body: String) {
        val f = clean(body).fold()
        if (reference == null) reference = findReference(f)
        if (step.final) return
        findExpected(f)?.let { expected = it }
        // N'importe quel email peut parler de retard : le corps ne compte que si l'objet annonce un changement
        if (step == Step.UPDATED && late.containsMatchIn(f)) delayed = true
    }

    private fun findReference(f: String) =
        if (sender === AMAZON) amazonOrder.find(f)?.value else tracking.find(f)?.groupValues?.get(1)?.uppercase()

    private fun findExpected(f: String) = dateLabel.findAll(f).firstNotNullOfOrNull { parseDate(it.groupValues[1], dayOf(received)) }

    companion object {
        private val AMAZON = Sender("Amazon", "amazon.fr", "amazon.com", "amazon.de", "amazon.es", "amazon.it", "amazon.co.uk", "amazon.com.be", "amazon.nl")

        /** Ajouter un transporteur ici suffit pour que ses emails soient reconnus. */
        private val senders = listOf(
            AMAZON,
            Sender("Colissimo", "colissimo.fr", "notif-colissimo-laposte.info"),
            Sender("La Poste", "laposte.fr", "laposte.info"),
            Sender("Chronopost", "chronopost.fr", "chronopost.com", "notif-build-laposte.info"),
            Sender("Mondial Relay", "mondialrelay.fr", "mondialrelay.com"),
            Sender("Relais Colis", "relaiscolis.com"),
            Sender("Colis Privé", "colisprive.com", "colisprive.fr"),
            Sender("DPD", "dpd.fr", "dpd.com", "dpdgroup.com", "network.pickup.fr"),
            Sender("GLS", "gls-france.com", "gls-group.com", "gls-group.eu"),
            Sender("UPS", "ups.com"),
            Sender("DHL", "dhl.com", "dhl.fr", "dhl.de"),
            Sender("FedEx", "fedex.com"),
            Sender("TNT", "tnt.com", "tnt.fr"),
        )
        val domains = senders.flatMap { it.domains.toList() }

        // « \b » ne traite pas les lettres accentuées de la même façon sur Android et sur toutes les versions de Java
        private const val EDGE = "(?:(?<=[\\p{L}\\d])(?![\\p{L}\\d])|(?<![\\p{L}\\d])(?=[\\p{L}\\d]))"
        private fun rx(p: String) = Regex(p.replace("\\b", EDGE), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        // Les objets d'Amazon commencent par l'état. Accents gardés : « livre » n'est pas « livré ».
        private val amazonRules = listOf(
            Step.ORDERED to rx("^(commandé|ordered)\\b"),
            Step.SHIPPED to rx("^(expédié|shipped)\\b"),
            Step.SHIPPED to rx("^votre (colis|commande)\\b.*\\bexpédiée?\\b"),
            Step.ORDERED to rx("^votre commande amazon"),
            Step.OUT_FOR_DELIVERY to rx("^(en cours de livraison|out for delivery)\\b"),
            Step.OUT_FOR_DELIVERY to rx("^(arrivée?|arriving) (aujourd|today)"),
            Step.READY_FOR_PICKUP to rx("^colis prêt pour le retrait"),
            Step.DELIVERED to rx("^(livré|delivered|collecté)\\b"),
            Step.UPDATED to rx("^tentative de livraison"),
            Step.UPDATED to rx("^mise à jour (concernant la|de la date de) livraison"),
            Step.UPDATED to rx("^delivery update"),
            Step.CANCELLED to rx("^(articles? annulés?|commande annulée)\\b"),
        )
        // Les autres l'écrivent n'importe où : la première règle qui convient gagne. « Sera livré demain » n'est pas « livré ».
        private val carrierRules = listOf(
            Step.READY_FOR_PICKUP to rx("(prêt|disponible|à retirer|vous attend|arrivé)\\b.*\\b(retrait|relais|point|locker|consigne|bureau)" +
                "|\\bà retirer\\b|\\bvous attend\\b|ready for (pick ?up|collection)"),
            Step.DELIVERED to rx("\\b(a (bien )?été|est|bien) (livré|distribué|remis|récupéré)|^(colis )?(livré|distribué)\\b|\\bcolis (livré|distribué)\\b" +
                "|(has been|was) delivered|^delivered\\b"),
            Step.OUT_FOR_DELIVERY to rx("en cours de livraison|en livraison|livr(é|aison)\\b.*aujourd|arrive aujourd|out for delivery|(delivered|arriving) today"),
            Step.SHIPPED to rx("\\b(expédiée?|pris en charge|en route|en chemin|en transit|en préparation)\\b|(sera|être) livré" +
                "|\\barrive (demain|bientôt|le|lundi|mardi|mercredi|jeudi|vendredi|samedi)\\b|livraison (est )?(prévue|programmée|demain)|suivi de votre colis" +
                "|\\b(shipped|on (its|the) way)\\b|will be delivered"),
        )

        private val quoted = Regex("[«\"“]\\s*(.+?)\\s*[»\"”]")
        private val trailingDots = Regex("(\\s*(\\.{2,}|…))+\\s*$")
        private val spaces = Regex("[\\s\\u00A0\\u202F\\u200B\\u200E\\u200F]+")
        private val links = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

        // Ce qui suit lit un texte sans accents ni majuscules, comme celui gardé pour la recherche
        private val amazonOrder = rx("\\b\\d{3}-\\d{7}-\\d{7}\\b")
        // Au moins six chiffres de suite ; le mot qui précède écarte les numéros de téléphone
        private val tracking = rx("(?:colis|suivi|expedition|envoi|parcel|tracking|shipment)(?: number| no| n[°ºo]| numero)?[^\\p{L}\\d\\n]{0,4}(?:n[°ºo]\\s*)?:?\\s*" +
            "\\b((?=[a-z0-9]*\\d{6})[a-z0-9]{8,30})\\b")
        private val others = rx("\\b(et|and) \\d+ (autres?|other|more)\\b")
        private val late = rx("\\b(en retard|retardee?|a pris du retard|running late|delayed)\\b")
        // La date est souvent sur la ligne qui suit son intitulé
        private val dateLabel = rx("(?:livraison (?:est )?(?:prevue|estimee|programmee)|arrivee?\\b|livre maintenant|nouvelle date|date de livraison|sera livree?" +
            "|retrait avant|a retirer avant|arriving|now arriving|estimated delivery|delivery date|will be delivered)(.{0,90})")
        private val fullDate = rx("\\b(\\d{1,2})(?:er)?\\s+(jan|fev|feb|mar|avr|apr|mai|may|juin|jun|juil|jul|aou|aug|sep|oct|nov|dec)\\p{L}*\\.?(?:\\s+(\\d{4}))?")
        private val numericDate = rx("\\b(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}))?\\b")
        private val months = mapOf("jan" to 1, "fev" to 2, "feb" to 2, "mar" to 3, "avr" to 4, "apr" to 4, "mai" to 5, "may" to 5, "juin" to 6, "jun" to 6,
            "juil" to 7, "jul" to 7, "aou" to 8, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12)
        private val weekdays = listOf("lundi" to "monday", "mardi" to "tuesday", "mercredi" to "wednesday", "jeudi" to "thursday", "vendredi" to "friday", "samedi" to "saturday", "dimanche" to "sunday")

        private fun clean(s: String) = s.replace(links, "").replace(spaces, " ").trim()

        /** Null si l'email ne parle pas d'un colis, comme une publicité du même magasin. */
        fun recognise(from: String, subject: String, received: Long): ParcelNotice? {
            val domain = from.substringAfterLast('@').trim().lowercase()
            val sender = senders.firstOrNull { s -> s.domains.any { domain == it || domain.endsWith(".$it") } } ?: return null
            val text = clean(Normalizer.normalize(subject, Normalizer.Form.NFC))
            val step = (if (sender === AMAZON) amazonRules else carrierRules).firstOrNull { it.second.containsMatchIn(text) }?.first ?: return null
            return ParcelNotice(sender, step, text, received)
        }

        /** Lit « demain », « vendredi » ou « 26 décembre », par rapport au jour de réception de l'email. */
        fun parseDate(text: String, today: LocalDate): LocalDate? {
            val s = text.fold()
            val full = fullDate.find(s); val m = full ?: numericDate.find(s)
            val day = m?.groupValues?.get(1)?.toInt() ?: 0
            val month = if (full != null) months[full.groupValues[2]] ?: 0 else m?.groupValues?.get(2)?.toInt() ?: 0
            val dateAt = if (m != null && month in 1..12 && day >= 1) m.range.first else Int.MAX_VALUE

            // Il peut y en avoir plusieurs, comme dans « demain. Commandé le 20 décembre » : la première est la bonne
            fun first(words: List<Pair<String, Int>>) = words.mapNotNull { (w, n) -> s.indexOf(w).takeIf { it >= 0 }?.let { it to n } }.minByOrNull { it.first }
            val relative = first(listOf("aujourd" to 0, "today" to 0, "ce jour" to 0, "apres-demain" to 2, "demain" to 1, "tomorrow" to 1))
            val weekday = first(weekdays.flatMapIndexed { i, (fr, en) -> ((i + 1 - today.dayOfWeek.value + 7) % 7).let { listOf(fr to it, en to it) } })

            if (relative != null && relative.first < dateAt && relative.first < (weekday?.first ?: Int.MAX_VALUE)) return today.plusDays(relative.second.toLong())
            // « vendredi 26 décembre » : la date en dit plus que le jour
            if (dateAt != Int.MAX_VALUE) {
                // En décembre, « 2 janvier » est celui de l'année suivante
                val year = m!!.groupValues[3].toIntOrNull() ?: (today.year + if (month < today.monthValue - 6) 1 else if (month > today.monthValue + 6) -1 else 0)
                try { return LocalDate.of(year, month, day) } catch (_: DateTimeException) {}
            }
            return weekday?.let { today.plusDays(it.second.toLong()) }
        }
    }
}

/** Un colis, reconstitué à partir de tous ses emails. */
class Parcel private constructor(val acc: Long) {
    /** [mid] retrouve l'email dans n'importe quel dossier. */
    class Entry(val notice: ParcelNotice, val acc: Long = 0, val id: Long = 0, val mid: String = "", val thread: String = "")

    private val list = mutableListOf<Entry>()
    /** Du plus ancien au plus récent. */
    val entries: List<Entry> get() = list
    var reference: String? = null; private set
    var product: String? = null; private set
    var step = Step.UPDATED; private set
    var expected: LocalDate? = null; private set
    var delayed = false; private set

    val carrier get() = list.first().notice.carrier
    val updated get() = list.last().notice.received
    val title get() = product ?: reference?.let { "Colis $it" } ?: "Colis"

    fun active(now: Long) = !step.final && now - updated < STALE_DAYS * 86_400_000L

    /** « Colis expédié · Livraison demain » */
    fun summary(today: LocalDate): String {
        val state = if (delayed && !step.final) "Colis retardé" else when (step) {
            Step.SHIPPED -> "Colis expédié"; Step.READY_FOR_PICKUP -> "Colis à retirer"; Step.DELIVERED -> "Colis livré"; Step.UPDATED -> "Colis en route"; else -> step.label
        }
        val day = expected?.takeIf { !step.final }?.let { formatDay(it, today, true) } ?: return state
        return state + (if (step == Step.READY_FOR_PICKUP) " · Avant " else " · Livraison ") + day
    }

    /** Le jour prévu, ou comment le colis a fini. */
    fun badge(today: LocalDate): String? {
        val e = expected
        return when {
            step == Step.CANCELLED -> step.label
            step == Step.DELIVERED -> formatDay(dayOf(updated), today, false).capital()
            e == null -> if (delayed) "Retardé" else null
            step == Step.READY_FOR_PICKUP -> "Avant " + formatDay(e, today, true)
            else -> formatDay(e, today, false).capital()
        }
    }
    private fun String.capital() = replaceFirstChar { it.titlecase(Locale.FRENCH) }

    private val several get() = step == Step.ORDERED && list.last().notice.otherProducts

    private fun matches(e: Entry): Boolean {
        val n = e.notice
        if (acc != e.acc || carrier != n.carrier) return false
        val p = product; val q = n.product
        val same = p != null && q != null && sameProduct(p, q)
        // Une commande peut partir en plusieurs colis, dont l'email de commande ne nomme que le premier
        if (reference != null && n.reference != null) return reference == n.reference && (same || p == null || q == null || several)
        // Sans numéro à comparer, le même produit a pu être commandé à nouveau depuis
        return same && !step.final
    }

    private fun add(e: Entry) {
        val n = e.notice
        val rename = list.isNotEmpty() && several
        list += e
        if (reference == null) reference = n.reference
        n.product?.let { if (product == null || rename || it.length > product!!.length) product = it }
        n.expected?.let { expected = it }
        if (n.step > step) step = n.step
        delayed = n.delayed
    }

    companion object {
        private const val STALE_DAYS = 30L

        fun group(entries: Collection<Entry>): List<Parcel> {
            val out = mutableListOf<Parcel>()
            for (e in entries.sortedBy { it.notice.received }) (out.lastOrNull { it.matches(e) } ?: Parcel(e.acc).also { out += it }).add(e)
            return out
        }

        /** Les objets coupent les longs noms, pas toujours au même endroit. */
        private fun sameProduct(a: String, b: String): Boolean {
            val x = a.lowercase(); val y = b.lowercase()
            return x == y || (minOf(x.length, y.length) >= 8 && (x.startsWith(y) || y.startsWith(x)))
        }

        fun formatDay(day: LocalDate, today: LocalDate, inSentence: Boolean): String = when (ChronoUnit.DAYS.between(today, day)) {
            0L -> "aujourd'hui"; 1L -> "demain"; in 2L..6L -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.FRENCH)
            else -> (if (inSentence) "le " else "") + day.format(DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH))
        }

        /** La prochaine livraison d'abord, puis les colis sans date, les dernières nouvelles en premier. */
        val byDelivery: Comparator<Parcel> = compareBy<Parcel, LocalDate?>(nullsLast()) { it.expected }.thenByDescending { it.updated }
    }
}

/** Tous les colis, à un instant donné. */
class ParcelList(all: List<Parcel> = emptyList(), now: Long = System.currentTimeMillis()) {
    val active = all.filter { it.active(now) }.sortedWith(Parcel.byDelivery)
    val history = all.filter { !it.active(now) }.sortedByDescending { it.updated }
    private val byMail = all.flatMap { p -> p.entries.map { (it.acc to it.mid) to p } }.toMap()
    /** Le colis dont parle le dernier email d'une conversation. */
    fun of(c: Conversation) = c.latest.let { byMail[it.acc to it.mid] }
}

/** Lit les colis dans les emails déjà téléchargés. Rien n'est demandé aux transporteurs. */
class ParcelStore(private val db: Db) {
    private class Read(val body: Boolean, val entry: Parcel.Entry?)
    private val known = ConcurrentHashMap<Pair<Long, String>, Read>()

    fun load(): ParcelList {
        val mails = db.parcelMails(System.currentTimeMillis() - MAX_AGE)
        val entries = mails.mapNotNull { m ->
            val key = m.acc to m.mid
            val hasBody = m.raw || m.preview.isNotEmpty()
            val old = known[key]
            if (old != null && (old.entry == null || old.body || !hasBody)) old.entry?.let { Parcel.Entry(it.notice, m.acc, m.id, m.mid, m.thread) }
            else {
                val e = ParcelNotice.recognise(m.from, m.subject, m.date)?.let { n -> if (hasBody) n.readBody(text(m)); Parcel.Entry(n, m.acc, m.id, m.mid, m.thread) }
                known[key] = Read(hasBody, e); e
            }
        }
        known.keys.retainAll(mails.map { it.acc to it.mid }.toSet())
        return ParcelList(Parcel.group(entries))
    }

    /** Les deux versions d'un email, texte et HTML, peuvent différer. */
    private fun text(m: Msg): String = try {
        db.rawFile(m.id).takeIf { it.exists() }?.let { f -> Mime.parse(f).let { it.text + "\n" + (it.html?.let(Mime::toText) ?: "") } }
    } catch (e: Exception) { null } ?: db.bodyText(m.id)

    companion object { const val MAX_AGE = 120 * 86_400_000L }
}
