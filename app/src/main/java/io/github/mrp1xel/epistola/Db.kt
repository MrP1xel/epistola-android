// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Ce que la synchronisation sait d'un nouveau message. */
class NewMsg(
    val uid: Long, val mid: String, val refs: List<String>, val subject: String, val fromName: String, val from: String,
    val to: String, val cc: String, val date: Long, val unread: Boolean, val star: Boolean, val important: Boolean,
    val answered: Boolean, val attachments: List<String>, val size: Long,
)

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "epistola.db", null, 2) {
    private val mailDir = File(ctx.filesDir, "mail").apply { mkdirs() }

    /** Augmente à chaque modification : l'interface relit alors ce qu'elle affiche. */
    val version = MutableStateFlow(0L)
    fun bump() { synchronized(version) { version.value++ } }

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging(); db.setForeignKeyConstraintsEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        """
        CREATE TABLE accounts(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, email TEXT, sender TEXT, ihost TEXT, iport INT, isec TEXT,
          shost TEXT, sport INT, ssec TEXT, user TEXT, secret TEXT, signature TEXT, pos INT, color INT, auth TEXT);
        CREATE TABLE folders(id INTEGER PRIMARY KEY AUTOINCREMENT, acc INT REFERENCES accounts(id) ON DELETE CASCADE, path TEXT, name TEXT, parent TEXT,
          role TEXT, unread INT DEFAULT 0, total INT DEFAULT 0, sel INT, uidv INT DEFAULT 0, lastuid INT DEFAULT 0, want INT, pos INT DEFAULT 100000, UNIQUE(acc,path));
        CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, acc INT REFERENCES accounts(id) ON DELETE CASCADE,
          folder INT REFERENCES folders(id) ON DELETE CASCADE, uid INT, mid TEXT, thread TEXT, subj TEXT, fname TEXT, faddr TEXT, tos TEXT, ccs TEXT,
          date INT, unread INT, star INT, imp INT, answered INT, att INT, preview TEXT DEFAULT '', raw INT DEFAULT 0, size INT, hidden INT DEFAULT 0,
          nfrom TEXT, nto TEXT, ncc TEXT, nsubj TEXT, nbody TEXT DEFAULT '', natt TEXT, UNIQUE(folder,uid));
        CREATE INDEX m_folder ON messages(folder, date);
        CREATE INDEX m_thread ON messages(acc, thread);
        CREATE INDEX m_mid ON messages(acc, mid);
        CREATE TABLE refs(acc INT REFERENCES accounts(id) ON DELETE CASCADE, mid TEXT, thread TEXT, PRIMARY KEY(acc, mid));
        CREATE TABLE ops(id INTEGER PRIMARY KEY AUTOINCREMENT, acc INT REFERENCES accounts(id) ON DELETE CASCADE, folder INT, uid INT, msg INT, type TEXT, arg TEXT, after INT)
        """.trimIndent().split(";").forEach { db.execSQL(it) }
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("ALTER TABLE accounts ADD COLUMN auth TEXT")
    }

    fun rawFile(id: Long) = File(mailDir, "$id.eml")

    private fun <T> query(sql: String, vararg args: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(map(c)) }
        }

    private fun exec(sql: String, vararg args: Any) = writableDatabase.execSQL(sql, args)

    fun <T> tx(block: () -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    // --- Comptes ---

    fun accounts(): List<Account> = query("SELECT * FROM accounts ORDER BY pos, id") { c ->
        fun s(n: String) = c.getString(c.getColumnIndexOrThrow(n)) ?: ""
        fun i(n: String) = c.getInt(c.getColumnIndexOrThrow(n))
        Account(i("id").toLong(), s("name"), s("email"), s("sender"),
            Server(s("ihost"), i("iport"), Security.valueOf(s("isec"))), Server(s("shost"), i("sport"), Security.valueOf(s("ssec"))),
            s("user"), Secrets.decrypt(s("secret")), s("signature"), i("pos"), i("color"), s("auth"))
    }

    fun saveAccount(a: Account): Long {
        val v = ContentValues().apply {
            put("name", a.name); put("email", a.email); put("sender", a.sender)
            put("ihost", a.imap.host); put("iport", a.imap.port); put("isec", a.imap.security.name)
            put("shost", a.smtp.host); put("sport", a.smtp.port); put("ssec", a.smtp.security.name)
            put("user", a.user); put("secret", Secrets.encrypt(a.password)); put("signature", a.signature); put("auth", a.auth)
        }
        val id = if (a.id == 0L) {
            val n = query("SELECT COALESCE(MAX(pos),-1)+1, COALESCE(MAX(color),-1)+1 FROM accounts") { it.getInt(0) to it.getInt(1) }.first()
            v.put("pos", n.first); v.put("color", n.second)
            writableDatabase.insertOrThrow("accounts", null, v)
        } else { writableDatabase.update("accounts", v, "id=?", arrayOf("${a.id}")); a.id }
        bump(); return id
    }

    fun deleteAccount(id: Long) {
        val ids = query("SELECT id FROM messages WHERE acc=? AND raw=1", id) { it.getLong(0) }
        exec("DELETE FROM accounts WHERE id=?", id)
        ids.forEach { rawFile(it).delete() }
        bump()
    }

    fun orderAccounts(ids: List<Long>) { tx { ids.forEachIndexed { i, id -> exec("UPDATE accounts SET pos=? WHERE id=?", i, id) } }; bump() }

    // --- Dossiers ---

    fun folders(acc: Long? = null): List<Folder> = query(
        "SELECT id,acc,path,name,parent,role,unread,total,sel,uidv,lastuid,want,pos FROM folders ${if (acc != null) "WHERE acc=$acc" else ""} ORDER BY acc,pos,name COLLATE NOCASE"
    ) { c ->
        Folder(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), Role.valueOf(c.getString(5)), c.getInt(6), c.getInt(7),
            c.getInt(8) == 1, c.getLong(9), c.getLong(10), c.getInt(11), c.getInt(12))
    }.sortedWith(compareBy({ it.position }, { it.role.ordinal }))

    fun folder(id: Long) = folders().firstOrNull { it.id == id }

    class FoundFolder(val path: String, val name: String, val parent: String, val role: Role, val selectable: Boolean)

    fun syncFolders(acc: Long, found: List<FoundFolder>) {
        val gone = folders(acc).filter { f -> found.none { it.path == f.path } }
        tx {
            gone.forEach { deleteMessages(messageIds(it.id)); exec("DELETE FROM folders WHERE id=?", it.id) }
            for (f in found) {
                exec("INSERT OR IGNORE INTO folders(acc,path,want) VALUES(?,?,?)", acc, f.path, if (f.role == Role.INBOX) 300 else 100)
                exec("UPDATE folders SET name=?,parent=?,role=?,sel=? WHERE acc=? AND path=?", f.name, f.parent, f.role.name, if (f.selectable) 1 else 0, acc, f.path)
            }
        }
        bump()
    }

    fun setFolderState(id: Long, total: Int, uidv: Long, lastUid: Long) =
        exec("UPDATE folders SET total=?,uidv=?,lastuid=? WHERE id=?", total, uidv, lastUid, id)
    fun setUnread(id: Long, n: Int) = exec("UPDATE folders SET unread=? WHERE id=?", n, id)
    fun wantMore(id: Long) = exec("UPDATE folders SET want=want+300 WHERE id=?", id)
    fun orderFolders(ids: List<Long>) { tx { ids.forEachIndexed { i, id -> exec("UPDATE folders SET pos=? WHERE id=?", i, id) } }; bump() }

    // --- Messages ---

    private val cols = "m.id,m.acc,m.folder,m.uid,m.mid,m.thread,m.subj,m.fname,m.faddr,m.tos,m.ccs,m.date,m.unread,m.star,m.imp,m.answered,m.att,m.preview,m.raw,m.size,f.role"
    private fun msg(c: Cursor) = Msg(c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7),
        c.getString(8), c.getString(9), c.getString(10), c.getLong(11), c.getInt(12) == 1, c.getInt(13) == 1, c.getInt(14) == 1, c.getInt(15) == 1,
        c.getInt(16) == 1, c.getString(17), c.getInt(18) == 1, c.getLong(19), Role.valueOf(c.getString(20)))

    private val from = "FROM messages m JOIN folders f ON f.id=m.folder WHERE m.hidden=0"
    private val searchable = "f.role NOT IN ('DRAFTS','JUNK','TRASH')"

    // Un premier tri large : ParcelNotice vérifie ensuite le domaine exact et l'objet
    private val parcelMail = "f.role NOT IN ('DRAFTS','JUNK','TRASH','SENT') AND m.date>CAST(? AS INTEGER) AND (" + ParcelNotice.domains.joinToString(" OR ") { "m.faddr LIKE '%$it'" } + ")"
    fun parcelMails(since: Long) = query("SELECT $cols $from AND $parcelMail ORDER BY m.date", since, map = ::msg).distinctBy { it.acc to it.mid }
    fun bodyText(id: Long) = query("SELECT nbody FROM messages WHERE id=?", id) { it.getString(0) ?: "" }.firstOrNull() ?: ""

    private fun sqlOf(s: Source): Pair<String, List<String>> = when (s) {
        is Source.InFolder -> "m.folder=${s.id}" to emptyList()
        Source.Unified, Source.Inboxes -> "f.role='INBOX'" to emptyList()
        Source.Parcels -> parcelMail to listOf("${System.currentTimeMillis() - ParcelStore.MAX_AGE}")
        is Source.Smart -> Query.toSql(s.box.query).let { "$searchable AND ${it.first}" to it.second }
        is Source.Within -> sqlOf(s.whole).let { (w, a) -> "m.acc=${s.acc} AND ($w)" to a }
        is Source.Search -> Query.toSql(s.query).let { "$searchable AND ${it.first}" to it.second }
    }

    fun conversations(s: Source, limit: Int = 5000): List<Conversation> {
        val (w, a) = sqlOf(s)
        return query("SELECT $cols $from AND $w ORDER BY m.date DESC, m.id DESC LIMIT $limit", *a.toTypedArray(), map = ::msg)
            .groupBy { it.acc to it.thread }
            .map { (k, v) -> Conversation(k.first, k.second, v.distinctBy { it.mid }) }
    }

    /** Total et non lus ; un message présent dans plusieurs dossiers ne compte qu'une fois. */
    fun counts(s: Source): Pair<Int, Int> {
        val (w, a) = sqlOf(s)
        return query("SELECT COUNT(DISTINCT m.acc||m.mid), COUNT(DISTINCT CASE WHEN m.unread=1 THEN m.acc||m.mid END) $from AND $w", *a.toTypedArray()) {
            it.getInt(0) to it.getInt(1)
        }.first()
    }

    /** Toute la conversation, réponses envoyées comprises. */
    fun thread(acc: Long, thread: String, folder: Long?): List<Msg> {
        val all = query("SELECT $cols $from AND m.acc=? AND m.thread=? ORDER BY m.date, m.id", acc, thread, map = ::msg)
        return all.filter { it.folder == folder || it.role !in setOf(Role.TRASH, Role.JUNK, Role.DRAFTS) || all.all { o -> o.role == it.role } }
            .sortedBy { if (it.folder == folder) 0 else 1 }.distinctBy { it.mid }.sortedBy { it.date }
    }

    fun message(id: Long) = query("SELECT $cols FROM messages m JOIN folders f ON f.id=m.folder WHERE m.id=?", id, map = ::msg).firstOrNull()
    fun copies(m: Msg) = query("SELECT $cols $from AND m.acc=? AND m.mid=?", m.acc, m.mid, map = ::msg)
    fun messagesIn(folder: Long) = query("SELECT $cols $from AND m.folder=?", folder, map = ::msg)
    fun messageIds(folder: Long) = query("SELECT id FROM messages WHERE folder=?", folder) { it.getLong(0) }

    class Local(val id: Long, val unread: Boolean, val star: Boolean, val important: Boolean, val answered: Boolean)
    fun locals(folder: Long): Map<Long, Local> = query("SELECT uid,id,unread,star,imp,answered FROM messages WHERE folder=?", folder) {
        it.getLong(0) to Local(it.getLong(1), it.getInt(2) == 1, it.getInt(3) == 1, it.getInt(4) == 1, it.getInt(5) == 1)
    }.toMap()

    fun toFetch(folder: Long, limit: Int) = query("SELECT $cols $from AND m.folder=? AND m.raw=0 AND m.preview='' ORDER BY m.date DESC LIMIT $limit", folder, map = ::msg)

    private fun threadFor(acc: Long, mid: String, refs: List<String>): String {
        val ids = (refs + mid).distinct()
        val known = ids.flatMap { r -> query("SELECT thread FROM refs WHERE acc=? AND mid=?", acc, r) { it.getString(0) } }.distinct()
        val thread = known.firstOrNull() ?: mid
        known.drop(1).forEach {
            exec("UPDATE messages SET thread=? WHERE acc=? AND thread=?", thread, acc, it)
            exec("UPDATE refs SET thread=? WHERE acc=? AND thread=?", thread, acc, it)
        }
        ids.forEach { exec("INSERT OR REPLACE INTO refs(acc,mid,thread) VALUES(?,?,?)", acc, it, thread) }
        return thread
    }

    fun insert(f: Folder, list: List<NewMsg>) = tx {
        for (n in list) writableDatabase.insertWithOnConflict("messages", null, ContentValues().apply {
            put("acc", f.acc); put("folder", f.id); put("uid", n.uid); put("mid", n.mid); put("thread", threadFor(f.acc, n.mid, n.refs))
            put("subj", n.subject); put("fname", n.fromName); put("faddr", n.from); put("tos", n.to); put("ccs", n.cc); put("date", n.date)
            put("unread", n.unread); put("star", n.star); put("imp", n.important); put("answered", n.answered)
            put("att", n.attachments.isNotEmpty()); put("size", n.size)
            put("nfrom", "${n.fromName} ${n.from}".fold()); put("nto", n.to.fold()); put("ncc", n.cc.fold()); put("nsubj", n.subject.fold())
            put("natt", n.attachments.joinToString(" ").fold())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun setFlags(id: Long, unread: Boolean, star: Boolean, important: Boolean, answered: Boolean) =
        exec("UPDATE messages SET unread=?,star=?,imp=?,answered=? WHERE id=?", if (unread) 1 else 0, if (star) 1 else 0, if (important) 1 else 0, if (answered) 1 else 0, id)

    fun setBody(id: Long, preview: String, text: String, raw: Boolean) =
        exec("UPDATE messages SET preview=?,nbody=?,raw=? WHERE id=?", preview, text.take(60_000).fold(), if (raw) 1 else 0, id)

    fun deleteMessages(ids: Collection<Long>) {
        tx { ids.forEach { exec("DELETE FROM messages WHERE id=?", it) } }
        ids.forEach { rawFile(it).delete() }
    }

    fun contacts(prefix: String): List<Pair<String, String>> {
        val p = "%${prefix.fold()}%"
        return query("SELECT faddr, MAX(fname), COUNT(*) n FROM messages WHERE nfrom LIKE ? AND faddr<>'' GROUP BY faddr ORDER BY n DESC LIMIT 6", p) { it.getString(0) to it.getString(1) }
    }

    // --- Opérations à envoyer au serveur ---

    private fun flagSql(t: OpType) = when (t) {
        OpType.READ -> "unread=0"; OpType.UNREAD -> "unread=1"; OpType.STAR -> "star=1"; OpType.UNSTAR -> "star=0"
        OpType.IMPORTANT -> "imp=1"; OpType.UNIMPORTANT -> "imp=0"; else -> "hidden=1"
    }

    /** Applique tout de suite l'action sur la tablette et la met en file pour le serveur. */
    fun enqueue(msgs: List<Msg>, type: OpType, arg: String = "", after: Long = 0): List<Long> {
        val ids = tx {
            msgs.map { m ->
                exec("UPDATE messages SET ${flagSql(type)} WHERE id=?", m.id)
                val delta = when {
                    m.unread && (type == OpType.READ || type == OpType.MOVE || type == OpType.DELETE) -> -1
                    !m.unread && type == OpType.UNREAD -> 1
                    else -> 0
                }
                if (delta != 0) exec("UPDATE folders SET unread=MAX(0,unread+?) WHERE id=?", delta, m.folder)
                writableDatabase.insertOrThrow("ops", null, ContentValues().apply {
                    put("acc", m.acc); put("folder", m.folder); put("uid", m.uid); put("msg", m.id); put("type", type.name); put("arg", arg); put("after", after)
                })
            }
        }
        bump(); return ids
    }

    fun undo(ops: List<Long>) {
        tx {
            for (id in ops) query("SELECT msg FROM ops WHERE id=?", id) { it.getLong(0) }.firstOrNull()?.let { m ->
                exec("DELETE FROM ops WHERE id=?", id)
                exec("UPDATE messages SET hidden=0 WHERE id=?", m)
                exec("UPDATE folders SET unread=unread+1 WHERE id=(SELECT folder FROM messages WHERE id=? AND unread=1)", m)
            }
        }
        bump()
    }

    /** Fait réapparaître les messages dont le serveur a refusé l'opération. */
    fun failOps(ops: List<Op>) {
        tx { ops.forEach { exec("UPDATE messages SET hidden=0 WHERE id=?", it.msg); exec("DELETE FROM ops WHERE id=?", it.id) } }
        bump()
    }

    fun ops(acc: Long, now: Long = System.currentTimeMillis()) = query("SELECT id,acc,folder,uid,msg,type,arg FROM ops WHERE acc=? AND after<=? ORDER BY id", acc, now) {
        Op(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), OpType.valueOf(it.getString(5)), it.getString(6))
    }
    fun pendingUids(folder: Long) = query("SELECT uid FROM ops WHERE folder=?", folder) { it.getLong(0) }.toSet()
    fun doneOps(ids: List<Long>) = tx { ids.forEach { exec("DELETE FROM ops WHERE id=?", it) } }
}
