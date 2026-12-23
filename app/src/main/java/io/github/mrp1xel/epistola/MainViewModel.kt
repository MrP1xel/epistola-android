// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import java.io.File
import java.text.DateFormat
import java.util.Date

enum class Mode { NEW, REPLY, REPLY_ALL, FORWARD, DRAFT }

/** Le message auquel on répond, tant qu'il n'est pas dans le corps. */
class Quote(val head: String, val excerpt: String, val html: String)

class Compose(
    val key: Long, account: Long, to: String = "", cc: String = "", bcc: String = "", subject: String = "", val html: String = "",
    attachments: List<OutFile> = emptyList(), val inReplyTo: String? = null, val references: String = "", val draft: Msg? = null, val answered: Msg? = null, val mode: Mode = Mode.NEW, val quote: Quote? = null,
) {
    var account by mutableLongStateOf(account)
    var to by mutableStateOf(to); var cc by mutableStateOf(cc); var bcc by mutableStateOf(bcc); var subject by mutableStateOf(subject)
    var attachments by mutableStateOf(attachments)
    var busy by mutableStateOf(false); var error by mutableStateOf<String?>(null)
}

data class Notice(val text: String, val undo: (() -> Unit)? = null, val id: Long = System.nanoTime())

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App
    val db = app.db; val prefs = app.prefs; val engine = app.engine

    var accounts by mutableStateOf<List<Account>?>(null); private set
    var folders by mutableStateOf<List<Folder>>(emptyList()); private set
    var source by mutableStateOf<Source?>(null); private set
    var filter by mutableStateOf(ListFilter.ALL); private set
    private var loaded by mutableStateOf<List<Conversation>>(emptyList())
    var parcels by mutableStateOf(ParcelList()); private set
    private val parcelStore = ParcelStore(db)
    var smartCounts by mutableStateOf<Map<String, Pair<Int, Int>>>(emptyMap()); private set
    /** Conversation ouverte, et gardée visible même si elle ne correspond plus au filtre. */
    var openKey by mutableStateOf<String?>(null); private set
    var thread by mutableStateOf<List<Msg>>(emptyList()); private set
    /** Message précis demandé dans la conversation : il s'ouvre déplié. */
    var focus by mutableStateOf<Long?>(null); private set
    val selection = mutableStateListOf<String>()
    var compose by mutableStateOf<Compose?>(null)
    var notice by mutableStateOf<Notice?>(null)
    var search by mutableStateOf("")
    private var pinned: Conversation? = null

    private fun matches(c: Conversation) = when (filter) {
        ListFilter.ALL -> true; ListFilter.UNREAD -> c.unread; ListFilter.STARRED -> c.star; ListFilter.IMPORTANT -> c.important
    }
    val conversations by derivedStateOf { loaded.filter { matches(it) || it.key == openKey } }
    val folder get() = (source as? Source.InFolder)?.let { s -> folders.firstOrNull { it.id == s.id } }
    val merged get() = source !is Source.InFolder && source !is Source.Within
    val title: String get() = when (val s = source?.base) {
        is Source.InFolder -> folder?.title ?: ""; Source.Inboxes -> "Boîte de réception"; Source.Unified -> if (source is Source.Within) "Non lus" else "Tous les non lus"; is Source.Within -> ""; Source.Parcels -> "Colis"; is Source.Smart -> s.box.name; is Source.Search -> "Recherche"; null -> ""
    }

    init {
        viewModelScope.launch {
            db.version.collectLatest { delay(60); reload() }
        }
        viewModelScope.launch {
            snapshotFlow { prefs.smartMailboxes.value }.collectLatest { reload() }
        }
    }

    private suspend fun reload() {
        val s = source; val open = openKey
        val boxes = prefs.smartMailboxes.value
        val r = withContext(Dispatchers.IO) {
            val a = db.accounts(); val f = db.folders()
            val src = s?.takeIf { it !is Source.InFolder || f.any { x -> x.id == it.id } }
                ?: Source.Inboxes.takeIf { phone && prefs.phoneAccount == 0 && a.size > 1 }
                ?: a.sortedBy { if (phone && it.id.toInt() == prefs.phoneAccount) 0 else 1 }.firstNotNullOfOrNull { x -> f.firstOrNull { it.acc == x.id && it.role == Role.INBOX } }?.let { Source.InFolder(it.id) }
            Triple(a, f, src) to (src?.let { db.conversations(it) } ?: emptyList())
        }
        if (source != s) return
        val changedSource = source != r.first.third
        accounts = r.first.first; folders = r.first.second; source = r.first.third
        show(r.second)
        if (changedSource) refresh(false)
        if (open != null) readThread(open)
        parcels = withContext(Dispatchers.IO) { parcelStore.load() }
        smartCounts = withContext(Dispatchers.IO) { boxes.associate { it.name to db.counts(Source.Smart(it)) } }
    }

    /** L'email en cours de lecture reste dans la liste, même s'il n'est plus « non lu ». */
    private fun show(list: List<Conversation>) {
        val p = pinned?.takeIf { it.key == openKey }
        loaded = if (p == null || list.any { it.key == p.key } || thread.isEmpty() || source is Source.InFolder) list
        else (list + p.copy(msgs = p.msgs.map { m -> thread.firstOrNull { it.id == m.id } ?: m })).sortedByDescending { it.latest.date }
        selection.retainAll(loaded.map { it.key }.toSet())
    }

    private suspend fun readThread(key: String) {
        val (a, t) = key.split("|", limit = 2)
        val list = withContext(Dispatchers.IO) { db.thread(a.toLong(), t, (source as? Source.InFolder)?.id) }
        if (openKey != key) return
        if (list.isEmpty()) close() else thread = list
    }

    fun select(s: Source, f: ListFilter = if (s.base == Source.Unified) ListFilter.UNREAD else ListFilter.ALL) {
        source = s; filter = f; selection.clear(); close()
        if (s.base !is Source.Search) search = ""
        viewModelScope.launch { val l = withContext(Dispatchers.IO) { db.conversations(s) }; if (source == s) { loaded = l; refresh(false) } }
    }
    fun changeFilter(f: ListFilter) { filter = f; loaded.firstOrNull { it.key == openKey }?.let { if (!matches(it)) close() } }

    private var searchJob: Job? = null
    fun type(q: String) {
        search = q; searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(250)
            if (q.isBlank()) { if (source?.base is Source.Search) back?.let { select(it) } }
            else { if (source?.base !is Source.Search) back = source; source = scoped(Source.Search(q)); filter = ListFilter.ALL; val s = source!!
                val l = withContext(Dispatchers.IO) { db.conversations(s) }; if (source == s) { selection.clear(); if (l.none { it.key == openKey }) close(); show(l) } }
        }
    }
    private var back: Source? = null

    fun open(c: Conversation, message: Long? = null) {
        pinned = c; openKey = c.key; thread = emptyList(); focus = message
        viewModelScope.launch {
            readThread(c.key)
            delay(1200)
            if (openKey == c.key) markRead(thread.filter { it.unread })
        }
    }
    fun openParcel(e: Parcel.Entry) {
        val c = loaded.firstOrNull { it.acc == e.acc && it.thread == e.thread }
        if (c != null) open(c, e.id) else openMessage(e.id)
    }
    fun openMessage(id: Long) = viewModelScope.launch {
        val m = withContext(Dispatchers.IO) { db.message(id) } ?: return@launch
        val s = Source.InFolder(m.folder); source = s; filter = ListFilter.ALL; search = ""
        val l = withContext(Dispatchers.IO) { db.conversations(s) }
        loaded = l; l.firstOrNull { it.acc == m.acc && it.thread == m.thread }?.let { open(it, id) }
    }
    fun close() { openKey = null; thread = emptyList(); pinned = null }

    fun refresh(all: Boolean) {
        val list = accounts ?: return
        val f = folder; val only = (source as? Source.Within)?.acc
        engine.scope.launch {
            if (only != null && !all) list.firstOrNull { it.id == only }?.let { engine.syncAccount(it, true) }
            if (f != null) list.firstOrNull { it.id == f.acc }?.let { engine.syncFolder(it, f.id) }
            if (all) list.forEach { a -> launch { engine.syncAccount(a, true) } }
        }
    }
    // --- Le compte choisi, sur un téléphone ---

    private val phone get() = getApplication<App>().resources.configuration.smallestScreenWidthDp < 600
    /** Null quand on les a tous choisis. */
    val chosen get() = accounts?.let { l -> if (l.size > 1 && prefs.phoneAccount == 0) null else l.firstOrNull { it.id.toInt() == prefs.phoneAccount } ?: l.firstOrNull() }
    /** Le compte dont la liste montre les emails, ou null pour tous. */
    val shownAccount get() = accounts?.let { l -> l.singleOrNull() ?: ((source as? Source.Within)?.acc ?: folder?.acc)?.let { id -> l.firstOrNull { it.id == id } } }
    /** Limite une boîte au compte choisi. Sur tablette, elle les réunit toujours tous. */
    fun scoped(s: Source): Source = chosen?.takeIf { phone && (accounts?.size ?: 0) > 1 }?.let { Source.Within(it.id, s) } ?: s
    fun goHome() { val a = chosen; select(if (a == null) Source.Inboxes else Source.InFolder(roleFolder(a.id, Role.INBOX)?.id ?: return)) }
    fun choose(a: Account?) {
        prefs.phoneAccount = a?.id?.toInt() ?: 0
        val s = source?.base
        if (s == Source.Unified || s is Source.Smart) select(scoped(s), filter) else goHome()
    }

    private val growing get() = if (source == Source.Inboxes) folders.filter { it.role == Role.INBOX } else listOfNotNull(folder)
    /** Reste-t-il des emails plus anciens à télécharger ? Avec un filtre, on n'en cherche pas sans fin. */
    val hasMore get() = growing.any { it.uidValidity != 0L && it.want < it.total && (filter == ListFilter.ALL || it.want < 2000) }
    val unreadCount by derivedStateOf { folder?.unread ?: loaded.count { it.unread } }

    fun createFolder(a: Account, name: String) = viewModelScope.launch {
        notice = try { engine.createFolder(a, name); Notice("Dossier « $name » créé") } catch (e: Exception) { Notice("Création impossible : ${explain(e)}") }
    }

    private var more: Job? = null
    fun loadMore() {
        val l = growing.filter { it.uidValidity != 0L && it.want < it.total }
        if (more?.isActive == true || l.isEmpty()) return
        more = viewModelScope.launch(Dispatchers.IO) { for (f in l) launch { db.wantMore(f.id); accounts?.firstOrNull { it.id == f.acc }?.let { engine.syncFolder(it, f.id) } } }
    }

    // --- Actions ---

    fun targets(c: Conversation?): List<Conversation> = when {
        c != null && c.key !in selection -> listOf(c)
        selection.isNotEmpty() -> loaded.filter { it.key in selection }
        else -> loaded.filter { it.key == openKey }
    }

    private fun act(msgs: List<Msg>, type: OpType, copies: Boolean = true) = viewModelScope.launch(Dispatchers.IO) {
        val all = if (copies) msgs.flatMap { db.copies(it) }.distinctBy { it.id } else msgs
        val needed = all.filter {
            when (type) { OpType.READ -> it.unread; OpType.UNREAD -> !it.unread; OpType.STAR -> !it.star; OpType.UNSTAR -> it.star
                OpType.IMPORTANT -> !it.important; OpType.UNIMPORTANT -> it.important; else -> true }
        }
        if (needed.isEmpty()) return@launch
        db.enqueue(needed, type); needed.map { it.acc }.distinct().forEach { engine.push(it, 300) }
    }
    fun markRead(m: List<Msg>) { if (m.isNotEmpty()) act(m, OpType.READ) }
    fun setRead(l: List<Conversation>, read: Boolean) { act(if (read) l.flatMap { it.msgs } else l.map { it.latest }, if (read) OpType.READ else OpType.UNREAD); if (!read && l.any { it.key == openKey }) close() }
    fun setStar(l: List<Conversation>, on: Boolean) = act(if (on) l.map { it.latest } else l.flatMap { it.msgs }, if (on) OpType.STAR else OpType.UNSTAR)
    fun setImportant(l: List<Conversation>, on: Boolean) = act(if (on) l.map { it.latest } else l.flatMap { it.msgs }, if (on) OpType.IMPORTANT else OpType.UNIMPORTANT)
    fun starMessage(m: Msg) = act(listOf(m), if (m.star) OpType.UNSTAR else OpType.STAR)

    fun archiveRole(acc: Long): Folder? = folders.filter { it.acc == acc }.let { l -> l.firstOrNull { it.role == Role.ALL } ?: l.firstOrNull { it.role == Role.ARCHIVE } }
    fun roleFolder(acc: Long, r: Role) = folders.firstOrNull { it.acc == acc && it.role == r }
    fun canArchive(c: Conversation) = archiveRole(c.acc)?.let { a -> c.msgs.any { it.folder != a.id && it.role !in setOf(Role.ARCHIVE, Role.ALL, Role.TRASH, Role.DRAFTS) } } == true
    fun canTrash(c: Conversation) = roleFolder(c.acc, Role.TRASH) != null

    /** Déplace, avec six secondes pour annuler avant que le serveur ne soit prévenu. */
    fun move(l: List<Conversation>, what: String, dest: (Conversation) -> Folder?) {
        val wasOpen = l.any { it.key == openKey }
        val next = if (wasOpen) null else openKey
        viewModelScope.launch {
            val ops = withContext(Dispatchers.IO) {
                l.flatMap { c ->
                    val d = dest(c) ?: return@flatMap emptyList()
                    db.enqueue(c.msgs.filter { it.folder != d.id }, OpType.MOVE, d.path, System.currentTimeMillis() + 6000)
                }
            }
            if (ops.isEmpty()) return@launch
            if (next == null) close()
            selection.clear()
            // Classer soi-même en spam l'emporte : sinon l'email reviendrait aussitôt
            l.filter { dest(it)?.role == Role.JUNK }.forEach { c -> senderOf(c)?.let { prefs.accept(it, false) } }
            val n = l.size
            notice = Notice(if (n == 1) "Conversation $what" else if (what.startsWith("mise")) "$n conversations mises à la corbeille" else "$n conversations ${what}s", undo = { viewModelScope.launch(Dispatchers.IO) { db.undo(ops) } })
            l.groupBy { it.acc }.forEach { (acc, cs) -> engine.push(acc, 6200, cs.mapNotNull { dest(it)?.id }.toSet()) }
        }
    }
    // --- Expéditeurs acceptés ---

    /** La personne qui écrit dans une conversation, jamais soi-même. */
    fun senderOf(c: Conversation): String? { val mine = accounts.orEmpty().map { it.email.lowercase() }; return c.msgs.firstNotNullOfOrNull { m -> addressKey(m.from)?.takeIf { it !in mine || m.role == Role.JUNK } } }
    /** [chosen] : les emails sur lesquels l'option a été touchée, sortis de Spam dans tous les cas. */
    fun accept(address: String, on: Boolean, chosen: Set<Long> = emptySet()) {
        prefs.accept(address, on)
        notice = Notice(if (on) "Les emails de $address iront toujours dans la boîte de réception" else "$address n'est plus toujours accepté")
        if (on) viewModelScope.launch(Dispatchers.IO) { engine.clearJunk(chosen) }
    }

    fun archive(l: List<Conversation>) = move(l.filter { canArchive(it) }, "archivée") { archiveRole(it.acc) }
    fun trash(l: List<Conversation>) = move(l, "mise à la corbeille") { roleFolder(it.acc, Role.TRASH) }
    fun junk(l: List<Conversation>) = move(l, "signalée") { roleFolder(it.acc, Role.JUNK) }
    fun deleteForever(l: List<Conversation>) {
        if (l.any { it.key == openKey }) close()
        selection.clear(); act(l.flatMap { it.msgs }, OpType.DELETE, copies = false)
    }

    // --- Rédaction ---

    fun currentAccount(): Account? = accounts?.let { l -> l.firstOrNull { it.id == (thread.firstOrNull()?.acc ?: (source as? Source.Within)?.acc ?: folder?.acc ?: chosen?.id?.takeIf { phone }) } ?: l.firstOrNull() }
    private fun signature(a: Account?) = a?.signature?.takeIf { it.isNotBlank() }?.let { "<br><div>-- <br>${android.text.TextUtils.htmlEncode(it).replace("\n", "<br>")}</div>" } ?: ""

    fun newMail(to: String = "", subject: String = "", body: String = "", cc: String = "", files: List<Uri> = emptyList()) {
        val a = currentAccount() ?: return
        viewModelScope.launch {
            val f = files.mapNotNull { copyIn(it) }
            compose = Compose(System.nanoTime(), a.id, to, cc, subject = subject, html = android.text.TextUtils.htmlEncode(body).replace("\n", "<br>") + "<br>" + signature(a), attachments = f)
        }
    }

    suspend fun copyIn(u: Uri): OutFile? = withContext(Dispatchers.IO) {
        try {
            if (u.scheme != "content") return@withContext null
            val cr = app.contentResolver
            val name = cr.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "fichier"
            val f = File(File(app.cacheDir, "outgoing/${System.nanoTime()}").apply { mkdirs() }, Mime.safeName(name))
            cr.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
            OutFile(name, cr.getType(u) ?: "application/octet-stream", f)
        } catch (e: Exception) { notice = Notice("Pièce jointe illisible : ${explain(e)}"); null }
    }

    fun reply(m: Msg, mode: Mode) = viewModelScope.launch {
        try {
            val p = engine.body(m)
            val a = accounts!!.first { it.id == m.acc }
            val body = Mime.sanitize(p.html ?: Mime.plainToHtml(p.text).replace("<details>", "").replace("</details>", "").replace("<summary>Texte cité</summary>", ""))
            if (mode == Mode.DRAFT || mode == Mode.FORWARD) {
                val files = withContext(Dispatchers.IO) {
                    p.attachments.map { OutFile(it.name, it.type, Mime.extract(db.rawFile(m.id), it.index, File(app.cacheDir, "outgoing/${System.nanoTime()}"))) }
                }
                if (mode == Mode.DRAFT) {
                    compose = Compose(System.nanoTime(), a.id, p.to, p.cc, p.bcc, m.subject, body, files, p.inReplyTo, p.references, m, mode = mode); return@launch
                }
                val head = "<br>${signature(a)}<br><div>---------- Message transféré ----------<br>De : ${esc(m.sender)} &lt;${esc(m.from)}&gt;<br>Date : ${date(m.date)}<br>Objet : ${esc(m.subject)}<br>À : ${esc(p.to)}</div><br>"
                compose = Compose(System.nanoTime(), a.id, subject = prefix("Tr", m.subject), html = head + body, attachments = files, references = p.references, mode = mode)
                return@launch
            }
            val mine = accounts!!.map { it.email.lowercase() }.toSet()
            val sent = m.from.lowercase() in mine
            fun others(s: String, not: Set<String>) = try { Mime.addresses(Mime.parseAddresses(s).filter { it.address.lowercase() !in not }.toTypedArray()) } catch (e: Exception) { s }
            val to = if (sent) p.to else p.replyTo.ifBlank { m.from }
            val used = try { Mime.parseAddresses(to).map { it.address.lowercase() }.toSet() } catch (e: Exception) { emptySet() }
            val cc = if (mode == Mode.REPLY_ALL) listOf(if (sent) "" else p.to, p.cc).filter { it.isNotBlank() }.joinToString(", ") { others(it, mine + used) }.trim(',', ' ') else ""
            val head = "Le ${date(m.date)}, ${m.sender} a écrit :"
            val quote = Quote(head, m.preview.trim(), "<br><div>${esc(head)}</div><blockquote style=\"margin:0 0 0 .8ex;border-left:2px solid #ccc;padding-left:1ex\">$body</blockquote>")
            compose = Compose(System.nanoTime(), a.id, to, cc, subject = prefix("Re", m.subject), html = "<br>${signature(a)}", inReplyTo = p.messageId, references = p.references, answered = m, mode = mode, quote = quote)
        } catch (e: Exception) { notice = Notice(explain(e)) }
    }
    private fun esc(s: String) = android.text.TextUtils.htmlEncode(s)
    private fun date(d: Long) = DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, java.util.Locale.FRENCH).format(Date(d))
    private fun prefix(p: String, s: String) = if (Regex("^(re|tr|fwd?)\\s*:.*", RegexOption.IGNORE_CASE).matches(s) && (p == "Re") == s.startsWith("re", true)) s else "$p: $s"

    private fun outgoing(c: Compose, html: String) = Outgoing(accounts!!.first { it.id == c.account }, c.to, c.cc, c.bcc, c.subject, html, c.attachments, c.inReplyTo, c.references)

    fun send(c: Compose, html: String) = run(c, "Message envoyé") {
        try { if ((c.to + c.cc + c.bcc).isBlank()) throw Exception("Indiquez un destinataire"); listOf(c.to, c.cc, c.bcc).filter { it.isNotBlank() }.forEach { Mime.parseAddresses(it) } }
        catch (e: javax.mail.internet.AddressException) { throw Exception("Adresse incorrecte : ${e.ref ?: e.message}") }
        catch (e: IllegalArgumentException) { throw Exception("Adresse incorrecte : ${e.message}") }
        engine.send(outgoing(c, html), c.draft)
    }
    fun saveDraft(c: Compose, html: String) = run(c, "Brouillon enregistré") { engine.saveDraft(outgoing(c, html), c.draft) }

    private fun run(c: Compose, done: String, block: suspend () -> Unit) {
        if (c.busy) return
        c.busy = true; c.error = null
        viewModelScope.launch {
            try { block(); if (compose === c) compose = null; notice = Notice(done) } catch (e: Exception) { c.error = e.message ?: explain(e) } finally { c.busy = false }
        }
    }

    // --- Comptes et organisation ---

    suspend fun saveAccount(a: Account) {
        engine.check(a)
        withContext(Dispatchers.IO) { db.saveAccount(a) }
        engine.watch()
    }
    fun removeAccount(a: Account) = viewModelScope.launch { withContext(Dispatchers.IO) { db.deleteAccount(a.id) }; engine.forget(a.id); source = null; close(); engine.watch(); db.bump() }
    fun orderFolders(ids: List<Long>) = viewModelScope.launch(Dispatchers.IO) { db.orderFolders(ids) }
    fun orderAccounts(ids: List<Long>) = viewModelScope.launch(Dispatchers.IO) { db.orderAccounts(ids) }
    suspend fun logo(m: Msg, p: ParsedMail): android.graphics.Bitmap? {
        if (!prefs.logos) return null
        val own = accounts?.firstOrNull { it.id == m.acc }?.let { a -> HeaderTools.baseDomain(m.from.substringAfterLast('@')).let { d -> d != null && (d == HeaderTools.baseDomain(a.email.substringAfterLast('@')) || d == HeaderTools.baseDomain(a.imap.host)) } } == true
        return if (own || HeaderTools.authenticated(p.auth, m.from)) app.logos.load(m.from) else null
    }
}
