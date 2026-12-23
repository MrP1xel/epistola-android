// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    @Test fun query() {
        assertEquals("from:alice", Query.normalize(" from: alice"))
        assertEquals("(m.nfrom LIKE ? ESCAPE '\\') AND m.unread=1" to listOf("%helene%"), Query.toSql("from: Hélène is:unread"))
        assertEquals(listOf("%100\\% sur%"), Query.toSql("subject:\"100% sur\"").second)
        assertEquals(6, Query.toSql("mot").second.size)
        assertTrue(SmartMailbox("x", "is: unread from:a").onlyUnread)
    }
    @Test fun acceptedSenders() {
        assertEquals("alice@exemple.fr", addressKey(" Alice@Exemple.FR "))
        assertEquals("alice@exemple.fr", addressKey("Alice <alice@exemple.fr>"))
        for (bad in listOf("", "alice", "@exemple.fr", "alice@exemple", "a@b.fr, c@d.fr")) assertNull(bad, addressKey(bad))
    }
    @Test fun forgedSenders() {
        assertTrue(HeaderTools.forged(listOf("mx.google.com; spf=fail smtp.mailfrom=a@b.fr;\r\n dmarc=fail (p=REJECT sp=REJECT dis=NONE) header.from=b.fr")))
        assertTrue(HeaderTools.forged(listOf("spf=fail; dmarc=fail action=quarantine header.from=b.fr")))
        assertFalse(HeaderTools.forged(listOf("mx.google.com; dmarc=fail (p=NONE sp=NONE dis=NONE) header.from=exemple.fr")))
        assertFalse(HeaderTools.forged(listOf("mx.google.com; dmarc=pass (p=REJECT) header.from=b.fr")))
        assertFalse(HeaderTools.forged(emptyList()))
    }
    @Test fun unsubscribe() {
        assertEquals("https://e.com/u", HeaderTools.unsubscribe("<mailto:a@e.com>, <https://e.com/u>"))
        assertEquals("mailto:a@e.com?subject=x", HeaderTools.unsubscribe("<mailto:a@e.com?subject=x>"))
        assertNull(HeaderTools.unsubscribe(null))
    }
    @Test fun auth() {
        val h = listOf("mx; dkim=pass (2048-bit key; secure) header.d=mail.shop.co.uk; spf=pass; dmarc=pass header.from=shop.co.uk")
        assertEquals("DKIM : pass · SPF : pass · DMARC : pass", HeaderTools.authSummary(h))
        assertTrue(HeaderTools.authenticated(h, "news@shop.co.uk"))
        assertFalse(HeaderTools.authenticated(h, "news@autre.co.uk"))
        assertFalse(HeaderTools.authenticated(listOf("mx; dmarc=fail header.from=shop.co.uk"), "a@shop.co.uk"))
        assertEquals("example.co.uk", HeaderTools.baseDomain("news.example.co.uk"))
    }
    @Test fun media() {
        val v = MediaLinks.classify("https://youtu.be/aqz-KE-bpKQ?t=1m30s") as MediaLink.Video
        assertEquals("aqz-KE-bpKQ", v.id); assertEquals(90, v.start)
        assertNull(MediaLinks.classify("https://youtube.com/watch?v=court"))
        assertEquals("Tour Eiffel", (MediaLinks.classify("https://www.google.com/maps/place/Tour+Eiffel") as MediaLink.Map).query)
        val at = MediaLinks.classify("https://www.google.fr/maps/@48.85,2.35,12z") as MediaLink.Map
        assertEquals("48.85,2.35", at.query); assertEquals(12, at.zoom)
        assertNull(MediaLinks.classify("https://www.google.com/maps/dir/a/b"))
        assertEquals(1, MediaLinks.find("a https://youtu.be/aqz-KE-bpKQ. <a href=\"https://www.youtube.com/watch?v=aqz-KE-bpKQ&amp;x=1\">").size)
    }
    @Test fun attachmentsAreSentUnchanged() {
        val data = "ligne 1\nligne 2\r\nfin\n".toByteArray()
        val f = java.io.File.createTempFile("piece", ".txt").apply { writeBytes(data); deleteOnExit() }
        val s = Server("h", 1, Security.NONE)
        val o = Outgoing(Account(1, "a", "a@e.test", "A", s, s, "a", "x"), "b@e.test", "", "", "Objet", "<p>Bonjour</p>", listOf(OutFile("pj.txt", "text/plain", f)), null, "")
        val out = java.io.ByteArrayOutputStream(); Mime.build(o).apply { saveChanges() }.writeTo(out)
        val back = javax.mail.internet.MimeMessage(Mime.session, out.toByteArray().inputStream()).content as javax.mail.Multipart
        assertArrayEquals(data, back.getBodyPart(1).inputStream.readBytes())
    }
}
