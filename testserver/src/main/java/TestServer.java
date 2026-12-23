import com.icegreen.greenmail.imap.ImapHostManager;
import com.icegreen.greenmail.store.MailFolder;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import java.util.*;

/** Deux comptes fictifs, alice@ et bob@exemple.test (mot de passe « secret »). IMAP 3143, SMTP 3025. */
public class TestServer {
    static Session session = Session.getInstance(new Properties());
    static long base = System.currentTimeMillis();

    static MimeMessage msg(String id, String from, String name, String to, String subject, String text, String html,
                           int minutesAgo, String... headers) throws Exception {
        final String mid = "<" + id + "@exemple.test>";
        MimeMessage m = new MimeMessage(session) {
            @Override protected void updateMessageID() throws MessagingException { setHeader("Message-ID", mid); }
        };
        m.setFrom(new InternetAddress(from, name, "UTF-8"));
        m.setRecipients(Message.RecipientType.TO, to);
        m.setSubject(subject, "UTF-8");
        m.setSentDate(new Date(base - minutesAgo * 60000L));
        if (html == null) m.setText(text, "UTF-8");
        else {
            MimeMultipart alt = new MimeMultipart("alternative");
            MimeBodyPart t = new MimeBodyPart(); t.setText(text, "UTF-8"); alt.addBodyPart(t);
            MimeBodyPart h = new MimeBodyPart(); h.setContent(html, "text/html; charset=utf-8"); alt.addBodyPart(h);
            m.setContent(alt);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) m.setHeader(headers[i], headers[i + 1]);
        m.saveChanges();
        return m;
    }

    static MimeMessage attach(MimeMessage m, String text, String name, String type, byte[] data) throws Exception {
        MimeMultipart mixed = new MimeMultipart("mixed");
        MimeBodyPart t = new MimeBodyPart(); t.setText(text, "UTF-8"); mixed.addBodyPart(t);
        MimeBodyPart a = new MimeBodyPart();
        a.setDataHandler(new jakarta.activation.DataHandler(new jakarta.mail.util.ByteArrayDataSource(data, type)));
        a.setFileName(name); a.setDisposition(Part.ATTACHMENT); mixed.addBodyPart(a);
        m.setContent(mixed); m.saveChanges();
        return m;
    }

    static void put(MailFolder f, MimeMessage m, Flags.Flag... flags) throws Exception {
        Flags fl = new Flags(); for (Flags.Flag x : flags) fl.add(x);
        f.appendMessage(m, fl, m.getSentDate());
    }

    public static void main(String[] a) throws Exception {
        GreenMail gm = new GreenMail(new ServerSetup[]{
            new ServerSetup(3025, "0.0.0.0", "smtp"), new ServerSetup(3143, "0.0.0.0", "imap")});
        gm.start();
        GreenMailUser alice = gm.setUser("alice@exemple.test", "alice@exemple.test", "secret");
        GreenMailUser bob = gm.setUser("bob@exemple.test", "bob@exemple.test", "secret");
        ImapHostManager h = gm.getManagers().getImapHostManager();
        for (GreenMailUser u : List.of(alice, bob))
            for (String n : List.of("Sent", "Drafts", "Trash", "Junk", "Archive", "Projets", "Factures"))
                h.createMailbox(u, n);
        MailFolder in = h.getInbox(alice), inB = h.getInbox(bob);
        String me = "alice@exemple.test";
        for (int i = 0; i < 60; i++)
            put(in, msg("vieux" + i, "contact" + (i % 9) + "@exemple.test", "Contact " + (i % 9), me, "Ancien message n° " + (60 - i),
                "Contenu du message numéro " + (60 - i) + ". Rien de particulier.", null, 3000 + (60 - i) * 300), Flags.Flag.SEEN);
        put(in, msg("lettre", "info@github.com", "Lettre d'essai", me, "Votre lettre de décembre",
            "Bonjour, voici la lettre.", "<html><head><style>.t{background:#0f7f5b;color:#fff;padding:24px}</style></head><body><div class='t'><h1>Lettre de décembre</h1></div>"
            + "<p>Un <b>email HTML</b> avec une <a href='https://example.com/'>adresse</a> et une image distante&nbsp;:</p><img src='https://www.gnome.org/favicon.ico' width=48>"
            + "<script>document.body.innerHTML='SCRIPT EXECUTE'</script><table width=600><tr><td style='background:#eee;padding:12px'>Colonne 1</td><td>Colonne 2</td></tr></table></body></html>", 400,
            "List-Unsubscribe", "<mailto:stop@exemple.test?subject=unsubscribe>, <https://example.com/stop>",
            "Authentication-Results", "mx.exemple.test; spf=pass; dkim=pass (2048-bit key; secure) header.d=github.com; dmarc=pass header.from=github.com"));
        put(in, msg("fil1", "claire@exemple.test", "Claire Fontaine", me, "Réunion de janvier",
            "Bonjour Alice,\n\nEst-ce que le 12 janvier te convient ?\n\nClaire", null, 300), Flags.Flag.SEEN);
        put(h.getFolder(alice, "Sent"), msg("fil2", me, "Alice", "claire@exemple.test", "Re: Réunion de janvier",
            "Oui, le 12 me va très bien.\n\n> Est-ce que le 12 janvier te convient ?", null, 200, "In-Reply-To", "<fil1@exemple.test>", "References", "<fil1@exemple.test>"), Flags.Flag.SEEN);
        put(in, msg("fil3", "claire@exemple.test", "Claire Fontaine", me, "Re: Réunion de janvier",
            "Parfait, à 14 h alors !\n\n> Oui, le 12 me va très bien.", null, 100, "In-Reply-To", "<fil2@exemple.test>", "References", "<fil1@exemple.test> <fil2@exemple.test>"));
        put(in, msg("video", "marc@exemple.test", "Marc Élan", me, "Une vidéo et une carte",
            "Regarde : https://www.youtube.com/watch?v=aqz-KE-bpKQ\nOn se retrouve ici : https://www.google.com/maps/place/Tour+Eiffel", null, 60), Flags.Flag.FLAGGED);
        put(in, attach(msg("facture", "compta@exemple.test", "Comptabilité", me, "Facture n° 2026-114", "x", null, 30),
            "Bonjour,\n\nVeuillez trouver la facture en pièce jointe.", "facture-2026-114.txt", "text/plain", "Total : 114,00 EUR\n".getBytes()));
        put(h.getFolder(alice, "Projets"), msg("projet", "nora@exemple.test", "Nora Petit", me, "Avancement du projet",
            "Le premier lot est terminé.", null, 900));
        put(inB, msg("bob1", "alice@exemple.test", "Alice", "bob@exemple.test", "Salut Bob", "On déjeune ensemble demain ?", null, 45));
        put(inB, msg("bob2", "nora@exemple.test", "Nora Petit", "bob@exemple.test", "Compte rendu", "Voici le compte rendu de la semaine.", null, 500));
        System.out.println("READY");
        Thread.currentThread().join();
    }
}
