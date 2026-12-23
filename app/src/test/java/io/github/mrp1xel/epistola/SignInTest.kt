// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread

/** Connexion par jeton (XOAUTH2) face à de petits serveurs qui n'acceptent que « bon ». */
class SignInTest {
    private fun expected(token: String) = Base64.getEncoder().encodeToString("user=a@e.test\u0001auth=Bearer $token\u0001\u0001".toByteArray())

    private fun serve(greeting: String, answer: (String, (String) -> Unit) -> Unit): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: java.io.IOException) { break }
                thread(isDaemon = true) {
                    s.use {
                        val r = s.getInputStream().bufferedReader(); val w = s.getOutputStream()
                        val send = { l: String -> w.write("$l\r\n".toByteArray()); w.flush() }
                        try { send(greeting); while (true) answer(r.readLine() ?: break, send) } catch (_: java.io.IOException) {}
                    }
                }
            }
        }
        return server
    }

    private fun imap() = serve("* OK IMAP4rev1") { line, send ->
        val tag = line.substringBefore(' ')
        when {
            "CAPABILITY" in line -> { send("* CAPABILITY IMAP4rev1 SASL-IR AUTH=XOAUTH2 AUTH=PLAIN"); send("$tag OK") }
            "AUTHENTICATE XOAUTH2" in line -> send(if (line.endsWith(expected("bon"))) "$tag OK" else "$tag NO refusé")
            "LOGOUT" in line -> { send("* BYE"); send("$tag OK") }
            else -> send("$tag OK")
        }
    }

    private fun smtp() = serve("220 test ESMTP") { line, send ->
        when {
            line.startsWith("EHLO") -> { send("250-test"); send("250 AUTH PLAIN XOAUTH2") }
            line.startsWith("AUTH XOAUTH2") -> send(if (line.endsWith(expected("bon"))) "235 ok" else "535 refusé")
            line.startsWith("QUIT") -> send("221 bye")
            else -> send("250 ok")
        }
    }

    private fun account(i: Int, s: Int) = Account(1, "a", "a@e.test", "A", Server("localhost", i, Security.NONE), Server("localhost", s, Security.NONE), "a@e.test", "", auth = DeviceAccounts.GOOGLE)

    @Test fun expiredTokenIsRenewedOnce() {
        imap().use { i -> smtp().use { s ->
            val a = account(i.localPort, s.localPort)
            val refused = mutableListOf<String?>()
            val tokens: TokenSource = { _, old -> refused += old; if (old == null) "perime" else "bon" }
            openStore(a, tokens).apply { assertTrue(isConnected); close() }
            assertTrue(transport(a, tokens) { it.isConnected })
            assertEquals(listOf(null, "perime", null, "perime"), refused)
        } }
    }

    @Test fun refusedAccountDoesNotLoop() {
        imap().use { i ->
            var calls = 0
            val e = assertThrows(SignInException::class.java) { openStore(account(i.localPort, 1), { _, _ -> calls++; "mauvais" }) }
            assertEquals(2, calls); assertTrue(explain(e).startsWith("Connexion refusée"))
        }
    }

    @Test fun passwordAccountsNeverAskForAToken() {
        val a = account(1, 1).copy(auth = "", password = "secret")
        assertEquals("secret", signedIn(a, { _, _ -> error("jeton demandé") }) { it })
    }

    @Test fun blockedAccountIsExplained() {
        for (e in listOf("ERROR", "ServiceDisabled")) assertTrue("Protection Avancée" in DeviceAccounts.explainGoogle(e))
    }

    @Test fun unregisteredBuildSuggestsAppPassword() {
        assertTrue("mot de passe d'application" in DeviceAccounts.explainGoogle("UNREGISTERED_ON_API_CONSOLE"))
    }
}
