// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPMessage
import com.sun.mail.imap.IMAPStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import javax.mail.*
import javax.mail.event.MessageCountAdapter
import javax.mail.event.MessageCountEvent
import javax.mail.internet.InternetAddress

const val IMPORTANT_KEYWORD = "\$label1"

sealed interface Status { data object Idle : Status; data object Busy : Status; data class Error(val text: String) : Status }

fun explain(e: Throwable): String {
    val chain = generateSequence(e) { it.cause ?: (it as? MessagingException)?.nextException }.take(6).toList()
    return when {
        chain.any { it is AuthenticationFailedException } -> "Identifiant ou mot de passe refusé"
        chain.any { it is java.net.UnknownHostException } -> "Serveur introuvable ou pas de connexion Internet"
        chain.any { it is javax.net.ssl.SSLException } -> "Connexion sécurisée impossible (certificat ou type de chiffrement)"
        chain.any { it is java.net.SocketTimeoutException || it is java.net.ConnectException } -> "Le serveur ne répond pas"
        chain.any { it is SendFailedException } -> "Destinataire refusé : ${chain.last().message}"
        else -> chain.last().message ?: e.javaClass.simpleName
    }
}

private fun props(s: Server, proto: String, idle: Boolean = false) = Properties().apply {
    val p = "mail.$proto"
    put("$p.connectiontimeout", "15000"); put("$p.writetimeout", "60000")
    if (!idle) put("$p.timeout", "45000")
    put("$p.ssl.checkserveridentity", "true")
    if (s.security == Security.STARTTLS) { put("$p.starttls.enable", "true"); put("$p.starttls.required", "true") }
    put("$p.peek", "true"); put("$p.fetchsize", "262144"); put("$p.connectionpoolsize", "1")
}

/** Connecte avec le mot de passe, ou avec un jeton du compte Android ; un jeton refusé est renouvelé une fois. */
internal fun <T> signedIn(a: Account, tokens: TokenSource, connect: (String) -> T): T {
    if (a.auth.isEmpty()) return connect(a.password)
    val token = tokens(a, null)
    return try { connect(token) } catch (e: AuthenticationFailedException) {
        val fresh = tokens(a, token)
        try { connect(fresh) } catch (e: AuthenticationFailedException) { throw SignInException("Connexion refusée par le serveur (${e.message})") }
    }
}

private fun Properties.oauth(a: Account, proto: String) = apply { if (a.auth.isNotEmpty()) put("mail.$proto.auth.mechanisms", "XOAUTH2") }

internal fun openStore(a: Account, tokens: TokenSource, idle: Boolean = false): IMAPStore {
    val proto = if (a.imap.security == Security.SSL) "imaps" else "imap"
    val session = Session.getInstance(props(a.imap, proto, idle).oauth(a, proto))
    return signedIn(a, tokens) { secret -> (session.getStore(proto) as IMAPStore).apply { connect(a.imap.host, a.imap.port, a.user, secret) } }
}

internal fun <T> transport(a: Account, tokens: TokenSource, block: (Transport) -> T): T {
    val proto = if (a.smtp.security == Security.SSL) "smtps" else "smtp"
    val session = Session.getInstance(props(a.smtp, proto).oauth(a, proto).apply { put("mail.$proto.auth", "true") })
    val t = signedIn(a, tokens) { secret -> session.getTransport(proto).apply { connect(a.smtp.host, a.smtp.port, a.user, secret) } }
    try { return block(t) } finally { try { t.close() } catch (_: Exception) {} }
}

/** Une connexion IMAP, utilisée par une seule tâche à la fois. */
private class Conn(val acc: Account, val tokens: TokenSource) {
    private val mutex = Mutex()
    private var store: IMAPStore? = null
    suspend fun <T> use(block: suspend (IMAPStore) -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            val s = store?.takeIf { try { it.isConnected } catch (e: Exception) { false } } ?: openStore(acc, tokens).also { store = it }
            try { block(s) } catch (e: Throwable) {
                if (e !is CancellationException) { try { s.close() } catch (_: Exception) {}; store = null }
                throw e
            }
        }
    }
    fun close() { val s = store; store = null; try { s?.close() } catch (_: Exception) {} }
}

class Engine(private val db: Db, private val filesDir: File, private val tokens: TokenSource, private val accepted: () -> Set<String> = { emptySet() }) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val status = MutableStateFlow<Map<Long, Status>>(emptyMap())
    /** Nouveaux messages arrivés dans une boîte de réception. */
    var onNewMail: (Account, List<Long>) -> Unit = { _, _ -> }

    private class Link(val acc: Account, tokens: TokenSource) { val sync = Conn(acc, tokens); val ui = Conn(acc, tokens); val opening = Mutex(); val ops = Mutex() }
    private val links = ConcurrentHashMap<Long, Link>()
    private val recent = ConcurrentHashMap<String, Long>()
    private var watchers: Job? = null

    private fun link(a: Account): Link = links.compute(a.id) { _, old ->
        if (old != null && old.acc.copy(position = 0) == a.copy(position = 0)) old else { old?.let { scope.launch { it.sync.close(); it.ui.close() } }; Link(a, tokens) }
    }!!

    fun forget(id: Long) { links.remove(id)?.let { scope.launch { it.sync.close(); it.ui.close() } }; status.update { it - id } }

    private suspend fun tracked(acc: Long, block: suspend () -> Unit): Boolean {
        status.update { it + (acc to Status.Busy) }
        return try { block(); status.update { it + (acc to Status.Idle) }; true }
        catch (e: CancellationException) { status.update { it + (acc to Status.Idle) }; throw e }
        catch (e: Exception) { android.util.Log.w("Epistola", "sync", e); status.update { it + (acc to Status.Error(explain(e))) }; false }
    }

    /** Vérifie les deux serveurs avant d'enregistrer un compte. */
    suspend fun check(a: Account) = withContext(Dispatchers.IO) {
        try { openStore(a, tokens).close() } catch (e: Exception) { throw Exception("Réception (IMAP) : " + explain(e), e) }
        try { transport(a, tokens) {} } catch (e: Exception) { throw Exception("Envoi (SMTP) : " + explain(e), e) }
    }

    // --- Synchronisation ---

    suspend fun syncAccount(a: Account, everything: Boolean): Boolean = tracked(a.id) {
        drain(a)
        link(a).sync.use { store ->
            listFolders(a, store)
            val folders = db.folders(a.id).filter { it.selectable }
            folders.filter { it.role == Role.INBOX }.forEach { syncFolder(a, store, it); prefetch(store, it) }
            if (everything) for (f in folders.filter { it.role != Role.INBOX }) {
                currentCoroutineContext().ensureActive()
                try { syncFolder(a, store, f) } catch (e: FolderNotFoundException) { continue }
                prefetch(store, f, 40)
            }
            clearJunk(a, store, sync = !everything)
        }
    }

    suspend fun syncFolder(a: Account, id: Long): Boolean = tracked(a.id) {
        drain(a)
        link(a).sync.use { store -> db.folder(id)?.takeIf { it.selectable }?.let { syncFolder(a, store, it); prefetch(store, it); if (it.role == Role.JUNK) clearJunk(a, store, sync = false) } }
    }

    /** Cherche tout de suite dans Spam les emails des expéditeurs acceptés, sur tous les comptes. */
    fun clearJunk(chosen: Set<Long> = emptySet()) { for (a in db.accounts()) scope.launch { tracked(a.id) { drain(a); link(a).sync.use { clearJunk(a, it, true, chosen) } } } }

    /** Emails déjà examinés : un même email ne sort de Spam qu'une fois, même si un autre logiciel l'y remet. */
    private val examined = ConcurrentHashMap.newKeySet<String>()

    /** Remet dans la boîte de réception les emails des expéditeurs acceptés que le serveur a classés en spam, sauf adresse imitée. [chosen] : ceux que l'utilisateur a désignés. */
    private suspend fun clearJunk(a: Account, store: IMAPStore, sync: Boolean, chosen: Set<Long> = emptySet()) {
        val ok = accepted(); if (ok.isEmpty()) return
        val folders = db.folders(a.id).filter { it.selectable }
        val junk = folders.firstOrNull { it.role == Role.JUNK } ?: return
        val inbox = folders.firstOrNull { it.role == Role.INBOX } ?: return
        if (sync) syncFolder(a, store, junk)
        val new = db.messagesIn(junk.id).filter { addressKey(it.from) in ok && (it.id in chosen || "${it.acc}|${it.mid}" !in examined) }
        if (new.isEmpty()) return
        val jf = store.getFolder(junk.path) as IMAPFolder
        jf.open(javax.mail.Folder.READ_ONLY)
        val found = try {
            new.filter { m -> m.id in chosen || jf.getMessageByUID(m.uid)?.let { !HeaderTools.forged(it.getHeader("Authentication-Results")?.toList().orEmpty()) } == true }
        } finally { try { if (jf.isOpen) jf.close(false) } catch (_: Exception) {} }
        new.forEach { examined += "${it.acc}|${it.mid}" }
        if (found.isEmpty()) return
        db.enqueue(found, OpType.MOVE, inbox.path)
        drain(a)
        // Relue après le déplacement : les emails arrivent comme des nouveaux, avec leur notification
        db.folder(inbox.id)?.let { syncFolder(a, store, it); prefetch(store, it) }
    }

    private val names = mapOf(
        Role.SENT to listOf("sent", "sent items", "sent mail", "sent messages", "envoyes", "messages envoyes", "elements envoyes", "outbox"),
        Role.DRAFTS to listOf("drafts", "draft", "brouillons", "brouillon"),
        Role.TRASH to listOf("trash", "deleted", "deleted items", "deleted messages", "corbeille", "elements supprimes"),
        Role.JUNK to listOf("junk", "spam", "junk e-mail", "junk email", "indesirables", "courrier indesirable", "quarantaine"),
        Role.ARCHIVE to listOf("archive", "archives"),
    )

    private fun listFolders(a: Account, store: IMAPStore) {
        val all = store.defaultFolder.list("*").filterIsInstance<IMAPFolder>()
        val taken = mutableSetOf<Role>()
        val roles = HashMap<String, Role>()
        fun claim(path: String, r: Role) { if (path !in roles && taken.add(r)) roles[path] = r }
        for (f in all) {
            if (f.fullName.equals("INBOX", true)) claim(f.fullName, Role.INBOX)
            for (at in f.attributes) when (at.lowercase()) {
                "\\sent" -> claim(f.fullName, Role.SENT); "\\drafts" -> claim(f.fullName, Role.DRAFTS); "\\trash" -> claim(f.fullName, Role.TRASH)
                "\\junk" -> claim(f.fullName, Role.JUNK); "\\archive" -> claim(f.fullName, Role.ARCHIVE); "\\all" -> claim(f.fullName, Role.ALL)
                "\\flagged" -> claim(f.fullName, Role.STARRED); "\\important" -> claim(f.fullName, Role.IMPORTANT)
            }
        }
        for (f in all) names.entries.firstOrNull { f.name.fold() in it.value }?.let { claim(f.fullName, it.key) }
        db.syncFolders(a.id, all.map { f ->
            val selectable = (f.type and javax.mail.Folder.HOLDS_MESSAGES) != 0 && f.attributes.none { it.equals("\\Noselect", true) || it.equals("\\NonExistent", true) }
            Db.FoundFolder(f.fullName, f.name, f.fullName.substringBeforeLast(f.separator, ""), roles[f.fullName] ?: Role.NONE, selectable)
        })
    }

    private suspend fun syncFolder(a: Account, store: IMAPStore, f: Folder) {
        val start = System.currentTimeMillis()
        val jf = store.getFolder(f.path) as IMAPFolder
        jf.open(javax.mail.Folder.READ_ONLY)
        try {
            if (f.uidValidity != 0L && f.uidValidity != jf.uidValidity) db.deleteMessages(db.messageIds(f.id))
            val firstTime = f.uidValidity != jf.uidValidity
            val total = jf.messageCount
            val msgs = if (total == 0) emptyArray() else jf.getMessages(maxOf(1, total - f.want + 1), total)
            jf.fetch(msgs, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID); add(FetchProfile.Item.FLAGS) })
            val remote = LinkedHashMap<Long, Message>()
            msgs.forEach { if (!it.isExpunged) remote[jf.getUID(it)] = it }
            val local = db.locals(f.id)
            val busy = db.pendingUids(f.id) + recent.filter { it.key.startsWith("${f.id}:") && it.value >= start }.keys.map { it.substringAfter(':').toLong() }

            db.tx {
                db.deleteMessages(local.filter { (uid, _) -> uid !in remote }.values.map { it.id })
                for ((uid, m) in remote) {
                    val l = local[uid] ?: continue
                    if (uid in busy) continue
                    val fl = m.flags
                    val u = !fl.contains(Flags.Flag.SEEN); val s = fl.contains(Flags.Flag.FLAGGED); val i = fl.contains(IMPORTANT_KEYWORD); val r = fl.contains(Flags.Flag.ANSWERED)
                    if (l.unread != u || l.star != s || l.important != i || l.answered != r) db.setFlags(l.id, u, s, i, r)
                }
            }
            db.bump()
            val fresh = remote.keys.filter { it !in local && it !in busy }.sortedDescending()
            for (chunk in fresh.chunked(60)) {
                currentCoroutineContext().ensureActive()
                val part = chunk.map { remote.getValue(it) }.toTypedArray()
                jf.fetch(part, FetchProfile().apply {
                    add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.CONTENT_INFO); add(FetchProfile.Item.SIZE); add("References")
                })
                db.insert(f, chunk.zip(part).mapNotNull { (uid, m) -> try { describe(f, uid, m as IMAPMessage) } catch (e: MessageRemovedException) { null } })
                db.bump()
            }
            if (db.pendingUids(f.id).isEmpty()) db.setUnread(f.id, jf.unreadMessageCount)
            val top = remote.keys.maxOrNull() ?: f.lastUid
            db.setFolderState(f.id, total, jf.uidValidity, maxOf(top, if (firstTime) 0 else f.lastUid))
            db.bump()
            if (f.role == Role.INBOX && !firstTime) {
                val arrived = fresh.filter { it > f.lastUid }.toSet()
                if (arrived.isNotEmpty()) db.locals(f.id).filter { it.key in arrived && it.value.unread }.values.map { it.id }
                    .takeIf { it.isNotEmpty() }?.let { prefetch(store, f); onNewMail(a, it) }
            }
        } finally { try { if (jf.isOpen) jf.close(false) } catch (_: Exception) {} }
    }

    private val angle = Regex("<[^<>\\s]+>")
    private fun describe(f: Folder, uid: Long, m: IMAPMessage): NewMsg {
        fun <T> safe(d: T, b: () -> T?): T = try { b() ?: d } catch (e: MessageRemovedException) { throw e } catch (e: Exception) { d }
        val from = safe<InternetAddress?>(null) { m.from?.firstOrNull() as? InternetAddress }
        val fl = m.flags
        val refs = safe("") { m.getHeader("References")?.joinToString(" ") } + " " + safe("") { m.inReplyTo }
        return NewMsg(uid, safe("") { m.messageID }.ifBlank { "<local-${f.id}-$uid>" }, angle.findAll(refs).map { it.value }.distinct().toList(),
            safe("") { Mime.decode(m.subject) }, Mime.decode(from?.personal), from?.address ?: "",
            safe("") { Mime.addresses(m.getRecipients(Message.RecipientType.TO)) }, safe("") { Mime.addresses(m.getRecipients(Message.RecipientType.CC)) },
            safe(0L) { (m.receivedDate ?: m.sentDate)?.time }.let { d -> safe(d) { m.sentDate?.time?.takeIf { it <= System.currentTimeMillis() + 86400000 } } },
            !fl.contains(Flags.Flag.SEEN), fl.contains(Flags.Flag.FLAGGED), fl.contains(IMPORTANT_KEYWORD), fl.contains(Flags.Flag.ANSWERED),
            Mime.attachmentNames(m), safe(0L) { m.size.toLong() })
    }

    /** Télécharge d'avance les messages récents ; les gros ne donnent que leur aperçu. */
    private suspend fun prefetch(store: IMAPStore, f: Folder, limit: Int = 120) {
        val todo = db.toFetch(f.id, limit); if (todo.isEmpty()) return
        val jf = store.getFolder(f.path) as IMAPFolder
        jf.open(javax.mail.Folder.READ_ONLY)
        try {
            todo.forEachIndexed { i, m ->
                currentCoroutineContext().ensureActive()
                try {
                    val r = jf.getMessageByUID(m.uid) ?: return@forEachIndexed
                    if (m.size in 1..300_000) store(m.id, r)
                    else {
                        val text = Mime.textPart(r)?.let { p -> p.inputStream.use { s -> String(s.readNBytesCompat(65536)) }.let { if (p.isMimeType("text/html")) Mime.toText(it) else it } } ?: ""
                        db.setBody(m.id, Mime.previewOf(text), text, false)
                    }
                } catch (e: FolderClosedException) { throw e } catch (e: StoreClosedException) { throw e }
                catch (e: CancellationException) { throw e } catch (e: Exception) { db.setBody(m.id, " ", "", false) }
                if (i % 10 == 9) db.bump()
            }
        } finally { db.bump(); try { if (jf.isOpen) jf.close(false) } catch (_: Exception) {} }
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val b = ByteArray(8192)
        while (out.size() < n) { val r = read(b, 0, minOf(b.size, n - out.size())); if (r < 0) break; out.write(b, 0, r) }
        return out.toByteArray()
    }

    private fun store(id: Long, m: Message) {
        val f = db.rawFile(id); val tmp = File(f.path + "." + Thread.currentThread().id)
        tmp.outputStream().buffered().use { m.writeTo(it) }
        if (!tmp.renameTo(f)) error("Écriture impossible")
        val p = Mime.parse(f)
        db.setBody(id, Mime.previewOf(p.text), p.text, true)
    }

    suspend fun createFolder(a: Account, name: String) {
        withContext(Dispatchers.IO) {
            link(a).ui.use { s ->
                // Certains serveurs rangent tous les dossiers sous « INBOX »
                val root = try { s.personalNamespaces.firstOrNull()?.takeIf { it.fullName.isNotBlank() } } catch (_: MessagingException) { null }
                val f = root?.getFolder(name) ?: s.getFolder(name)
                if (f.exists()) error("Ce dossier existe déjà")
                if (!f.create(javax.mail.Folder.HOLDS_MESSAGES)) error("Le serveur a refusé ce dossier")
                f.isSubscribed = true
            }
        }
        syncAccount(a, false)
    }

    /** Contenu d'un message, téléchargé au besoin. */
    suspend fun body(m: Msg): ParsedMail = withContext(Dispatchers.IO) {
        val f = db.rawFile(m.id)
        if (!f.exists()) {
            val a = db.accounts().first { it.id == m.acc }; val l = link(a)
            l.opening.withLock {
                if (!f.exists()) l.ui.use { s ->
                    val jf = s.getFolder(db.folder(m.folder)!!.path) as IMAPFolder
                    jf.open(javax.mail.Folder.READ_ONLY)
                    try { store(m.id, jf.getMessageByUID(m.uid) ?: error("Ce message n'est plus sur le serveur")) } finally { try { jf.close(false) } catch (_: Exception) {} }
                }
            }
            db.bump()
        }
        Mime.parse(f)
    }

    // --- Actions ---

    /** Envoie au serveur les actions en attente. */
    suspend fun drain(a: Account) = link(a).ops.withLock {
        val todo = db.ops(a.id); if (todo.isEmpty()) return@withLock
        link(a).ui.use { s ->
            for ((key, ops) in todo.groupBy { Triple(it.folder, it.type, it.arg) }) {
                val path = db.folder(key.first)?.path
                if (path == null) { db.doneOps(ops.map { it.id }); continue }
                val jf = s.getFolder(path) as IMAPFolder
                try {
                    jf.open(javax.mail.Folder.READ_WRITE)
                    val msgs = jf.getMessagesByUID(ops.map { it.uid }.toLongArray()).filterNotNull().toTypedArray()
                    if (msgs.isNotEmpty()) apply(s, jf, msgs, key.second, key.third)
                } catch (e: FolderClosedException) { throw e } catch (e: StoreClosedException) { throw e }
                catch (e: MessagingException) {
                    if (!s.isConnected || e.cause is java.io.IOException) throw e
                    db.failOps(ops)
                    throw Exception("Action refusée par le serveur : ${explain(e)}", e)
                } finally { try { if (jf.isOpen) jf.close(false) } catch (_: Exception) {} }
                val now = System.currentTimeMillis()
                ops.forEach { recent["${it.folder}:${it.uid}"] = now }
                if (key.second == OpType.MOVE || key.second == OpType.DELETE) db.deleteMessages(ops.map { it.msg })
                db.doneOps(ops.map { it.id })
            }
        }
        recent.entries.removeAll { it.value < System.currentTimeMillis() - 600_000 }
        db.bump()
    }

    private fun apply(s: IMAPStore, f: IMAPFolder, m: Array<Message>, type: OpType, arg: String) {
        fun flag(x: Flags, on: Boolean) = f.setFlags(m, x, on)
        fun expunge() { try { f.expunge(m) } catch (e: MessagingException) { if (e is FolderClosedException) throw e; f.expunge() } }
        when (type) {
            OpType.READ -> flag(Flags(Flags.Flag.SEEN), true); OpType.UNREAD -> flag(Flags(Flags.Flag.SEEN), false)
            OpType.STAR -> flag(Flags(Flags.Flag.FLAGGED), true); OpType.UNSTAR -> flag(Flags(Flags.Flag.FLAGGED), false)
            OpType.IMPORTANT -> flag(Flags(IMPORTANT_KEYWORD), true); OpType.UNIMPORTANT -> flag(Flags(IMPORTANT_KEYWORD), false)
            OpType.DELETE -> { flag(Flags(Flags.Flag.DELETED), true); expunge() }
            OpType.MOVE -> {
                val dest = s.getFolder(arg)
                if (s.hasCapability("MOVE")) f.moveMessages(m, dest)
                else { f.copyMessages(m, dest); flag(Flags(Flags.Flag.DELETED), true); expunge() }
            }
        }
    }

    /** Lance l'envoi des actions, après le délai laissé pour annuler. */
    fun push(acc: Long, delayMs: Long = 0, refresh: Set<Long> = emptySet()) = scope.launch {
        delay(delayMs)
        val a = db.accounts().firstOrNull { it.id == acc } ?: return@launch
        if (tracked(acc) { drain(a) }) refresh.forEach { syncFolder(a, it) }
    }

    suspend fun send(o: Outgoing, draft: Msg?) = withContext(Dispatchers.IO) {
        val m = Mime.build(o)
        val rcpt = m.allRecipients ?: throw Exception("Aucun destinataire")
        m.removeHeader("Bcc")
        try { transport(o.account, tokens) { it.sendMessage(m, rcpt) } } catch (e: Exception) { throw Exception(explain(e), e) }
        // L'email est parti : une erreur de rangement ne doit plus faire croire le contraire
        scope.launch {
            tracked(o.account.id) {
                draft?.let { db.enqueue(listOf(it), OpType.DELETE) }
                if (!o.account.isGmail) append(o.account, Role.SENT, m, Flags.Flag.SEEN)
                drain(o.account)
            }
            db.folders(o.account.id).filter { it.role == Role.SENT || (draft != null && it.id == draft.folder) }.forEach { syncFolder(o.account, it.id) }
        }
    }

    suspend fun saveDraft(o: Outgoing, old: Msg?) = withContext(Dispatchers.IO) {
        if (db.folders(o.account.id).none { it.role == Role.DRAFTS }) throw Exception("Ce compte n'a pas de dossier Brouillons")
        try { append(o.account, Role.DRAFTS, Mime.build(o), Flags.Flag.DRAFT, Flags.Flag.SEEN) } catch (e: Exception) { throw Exception(explain(e), e) }
        old?.let { db.enqueue(listOf(it), OpType.DELETE) }
        scope.launch { db.folders(o.account.id).filter { it.role == Role.DRAFTS }.forEach { syncFolder(o.account, it.id) } }
    }

    private suspend fun append(a: Account, role: Role, m: Message, vararg flags: Flags.Flag) {
        val f = db.folders(a.id).firstOrNull { it.role == role } ?: return
        flags.forEach { m.setFlag(it, true) }
        link(a).ui.use { s -> (s.getFolder(f.path) as IMAPFolder).appendMessages(arrayOf(m)) }
    }

    // --- Arrivée des messages en direct ---

    /** Tant que l'application est visible : IDLE sur chaque boîte de réception, et une passe toutes les 5 minutes. */
    fun watch() {
        watchers?.cancel()
        watchers = scope.launch {
            for (a in db.accounts()) {
                launch {
                    var first = true
                    while (isActive) { syncAccount(a, everything = first); first = false; delay(300_000) }
                }
                launch { while (isActive) { try { idle(a) } catch (e: CancellationException) { throw e } catch (e: Exception) { }; delay(30_000) } }
            }
        }
    }

    fun unwatch() { watchers?.cancel(); watchers = null }

    private suspend fun idle(a: Account) = coroutineScope {
        val store = openStore(a, tokens, idle = true)
        val closer = launch { try { awaitCancellation() } finally { withContext(NonCancellable + Dispatchers.IO) { try { store.close() } catch (_: Exception) {} } } }
        try {
            if (!store.hasCapability("IDLE")) { delay(60_000); launch { syncAccount(a, false) }; return@coroutineScope }
            val f = store.getFolder("INBOX") as IMAPFolder
            f.open(javax.mail.Folder.READ_ONLY)
            val changed = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            f.addMessageCountListener(object : MessageCountAdapter() {
                override fun messagesAdded(e: MessageCountEvent) { changed.trySend(Unit) }
                override fun messagesRemoved(e: MessageCountEvent) { changed.trySend(Unit) }
            })
            f.addMessageChangedListener { changed.trySend(Unit) }
            val sync = launch { for (x in changed) { delay(400); syncAccount(a, false) } }
            // Rompt l'attente régulièrement, avant que le serveur ou le routeur ne coupe la connexion
            val beat = launch { while (isActive) { delay(540_000); try { f.doCommand { p -> p.noop(); null } } catch (_: Exception) { store.close() } } }
            try { while (currentCoroutineContext().isActive) runInterruptible { f.idle() } } finally { sync.cancel(); beat.cancel() }
        } finally { closer.cancel() }
    }
}
