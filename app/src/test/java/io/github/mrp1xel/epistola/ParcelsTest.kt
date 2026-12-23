// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Les mêmes cas que la version Linux. */
class ParcelsTest {
    private val amazon = "shipment-tracking@amazon.fr"
    private val order = "404-1234567-7654321"
    private val otherOrder = "404-9999999-7654321"
    private val today = LocalDate.of(2026, 12, 23) // un mercredi
    private fun at(daysAgo: Int) = today.minusDays(daysAgo.toLong()).atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun recognise(from: String, subject: String, daysAgo: Int = 0) = ParcelNotice.recognise(from, subject, at(daysAgo))
    private fun entry(daysAgo: Int, subject: String, body: String, acc: Long = 0) = Parcel.Entry(recognise(amazon, subject, daysAgo)!!.apply { readBody(body) }, acc)
    private fun step(from: String, subject: String, s: Step) = assertEquals(subject, s, recognise(from, subject)?.step)
    private fun date(text: String, y: Int, m: Int, d: Int) = assertEquals(text, LocalDate.of(y, m, d), ParcelNotice.parseDate(text, today))

    @Test fun amazonSubjects() {
        step(amazon, "Commandé : « Hunger Games, Tome 3 »", Step.ORDERED)
        step(amazon, "Expédié : « Hunger Games, Tome 3 »", Step.SHIPPED)
        step(amazon, "Expédié\u00a0: \"Hunger Games\"", Step.SHIPPED)
        step(amazon, "En cours de livraison : « X »", Step.OUT_FOR_DELIVERY)
        step(amazon, "Arrivée aujourd'hui : « X »", Step.OUT_FOR_DELIVERY)
        step(amazon, "Colis prêt pour le retrait", Step.READY_FOR_PICKUP)
        step(amazon, "Livré : « X »", Step.DELIVERED)
        step(amazon, "Mise à jour de la date de livraison", Step.UPDATED)
        step(amazon, "Article annulé : « X »", Step.CANCELLED)
        step(amazon, "Commande annulée", Step.CANCELLED)
        step(amazon, "Votre commande Amazon.fr de « X » a été expédiée !", Step.SHIPPED)
        assertEquals("Hunger Games, Tome 3", recognise(amazon, "Expédié : « Hunger Games, Tome 3... »")!!.product)
    }
    @Test fun carrierSubjects() {
        val s = "noreply@notif-colissimo-laposte.info"
        step(s, "Votre colis est en route", Step.SHIPPED)
        step(s, "Votre colis sera livré demain", Step.SHIPPED)
        step(s, "Votre colis sera livré aujourd'hui", Step.OUT_FOR_DELIVERY)
        step(s, "Votre colis est en cours de livraison", Step.OUT_FOR_DELIVERY)
        step(s, "Votre colis a été livré", Step.DELIVERED)
        step(s, "Votre colis a bien été distribué", Step.DELIVERED)
        step("info@mondialrelay.fr", "Votre colis est disponible dans votre Point Relais", Step.READY_FOR_PICKUP)
        step("x@dhl.com", "Your parcel has been delivered", Step.DELIVERED)
    }
    @Test fun ignored() {
        assertNull(recognise("store-news@amazon.fr", "Nos offres de Noël"))
        assertNull(recognise("store-news@amazon.fr", "Livraison demain avec Prime"))
        assertNull(recognise("store-news@amazon.fr", "Livre du mois : « X »"))
        assertNull(recognise(amazon, "Votre retour de « X »"))
        assertNull(recognise("info@laposte.fr", "Vos timbres à prix réduit"))
        // Pas du magasin dont il se réclame
        assertNull(recognise("a@amazon.fr.example.com", "Expédié : « X »"))
        assertNull(recognise("a@fakeamazon.fr", "Expédié : « X »"))
    }
    @Test fun dates() {
        date("aujourd'hui", 2026, 12, 23); date("demain", 2026, 12, 24); date("après-demain", 2026, 12, 25)
        date("vendredi", 2026, 12, 25); date("mardi", 2026, 12, 29); date("vendredi 8 janvier", 2027, 1, 8)
        date("26 décembre 2026", 2026, 12, 26); date("le 1er août 2027", 2027, 8, 1); date("26 déc. - 28 déc.", 2026, 12, 26)
        date("le 26/12/2026 avant 18h", 2026, 12, 26); date("demain, 8h - 12h. Commandé le 20 décembre", 2026, 12, 24)
        date("Thursday, December 24 tomorrow", 2026, 12, 24)
        assertNull(ParcelNotice.parseDate("bientôt", today)); assertNull(ParcelNotice.parseDate("31 février 2027", today))
    }
    @Test fun bodies() {
        val n = recognise(amazon, "Expédié : « Hunger Games »")!!
        n.readBody("Bonjour,\nhttps://www.amazon.fr/404-0000000-0000000\nLivraison prévue :\r\n  jeudi 24 décembre\n\nN° de commande\n$order")
        assertEquals(order, n.reference); assertEquals(LocalDate.of(2026, 12, 24), n.expected)
        assertEquals("6A12345678901", recognise("x@laposte.fr", "Votre colis 6A12345678901 est en route")!!.reference)
        val c = recognise("x@chronopost.fr", "Votre colis est en route")!!
        c.readBody("Service client 0969391391. Numéro de suivi : XY123456789FR")
        assertEquals("XY123456789FR", c.reference)
    }
    @Test fun grouping() {
        val p = Parcel.group(listOf(
            entry(0, "Livré : « Autre chose »", otherOrder),
            entry(1, "Expédié : « Hunger Games, Tome 3 : La… »", "$order Arrivée demain"),
            entry(3, "Commandé : « Hunger Games, Tome 3 : La révolte »", order)))
        assertEquals(2, p.size); assertEquals(2, p[0].entries.size); assertEquals(Step.SHIPPED, p[0].step)
        assertEquals("Hunger Games, Tome 3 : La révolte", p[0].product); assertEquals(today, p[0].expected); assertEquals(Step.DELIVERED, p[1].step)

        val several = Parcel.group(listOf(entry(5, "Commandé : « Livre » et 2 autres articles", order), entry(3, "Expédié : « Lampe de bureau »", order), entry(2, "Expédié : « Chargeur »", order)))
        assertEquals(listOf("Lampe de bureau", "Chargeur"), several.map { it.product }); assertEquals(2, several[0].entries.size)

        assertEquals(2, Parcel.group(listOf(entry(9, "Livré : « Café en grains »", ""), entry(1, "Expédié : « Café en grains »", ""))).size)
        // Deux comptes ne partagent pas leurs colis
        assertEquals(2, Parcel.group(listOf(entry(2, "Commandé : « X »", order, 1), entry(1, "Expédié : « X »", order, 2))).size)
    }
    @Test fun states() {
        val p = Parcel.group(listOf(entry(3, "Expédié : « X »", "$order Arrivée demain"), entry(1, "Mise à jour concernant la livraison", "$order Votre colis est en retard. Nouvelle date : samedi"))).single()
        assertTrue(p.delayed); assertEquals(Step.SHIPPED, p.step); assertEquals("Colis retardé · Livraison samedi", p.summary(today)); assertEquals("Samedi", p.badge(today))
        val s = Parcel.group(listOf(entry(0, "Expédié : « X »", "$order Arrivée demain"))).single()
        assertEquals("Colis expédié · Livraison demain", s.summary(today)); assertTrue(s.active(at(0)))
        assertFalse(Parcel.group(listOf(entry(40, "Expédié : « Perdu »", otherOrder))).single().active(at(0)))
        val d = Parcel.group(listOf(entry(1, "Livré : « X »", order))).single()
        assertFalse(d.active(at(0))); assertEquals("Colis livré", d.summary(today))
        assertTrue(Parcel.formatDay(today.minusDays(2), today, true).startsWith("le 21 d"))
    }
}
