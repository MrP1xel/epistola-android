// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import java.text.Normalizer

enum class Security(val label: String) { SSL("SSL/TLS"), STARTTLS("STARTTLS"), NONE("Aucun (non chiffré)") }

data class Server(val host: String, val port: Int, val security: Security)

data class Account(
    val id: Long = 0, val name: String, val email: String, val sender: String,
    val imap: Server, val smtp: Server, val user: String, val password: String,
    val signature: String = "", val position: Int = 0, val color: Int = 0,
    /** Type du compte Android qui fournit la connexion (« com.google »), ou vide si elle se fait par mot de passe. */
    val auth: String = "",
) {
    val isGmail get() = imap.host.endsWith("gmail.com") || imap.host.endsWith("googlemail.com")
}

enum class Role(val label: String?) {
    INBOX("Boîte de réception"), STARRED("Suivis"), IMPORTANT("Important"), DRAFTS("Brouillons"), SENT("Envoyés"),
    ARCHIVE("Archives"), ALL("Tous les messages"), JUNK("Spam"), TRASH("Corbeille"), NONE(null)
}

data class Folder(
    val id: Long, val acc: Long, val path: String, val name: String, val parent: String, val role: Role,
    val unread: Int, val total: Int, val selectable: Boolean, val uidValidity: Long, val lastUid: Long,
    val want: Int, val position: Int,
) {
    val title get() = role.label ?: name
    val colorKey get() = "folder:$acc:$path"
}

data class Msg(
    val id: Long, val acc: Long, val folder: Long, val uid: Long, val mid: String, val thread: String,
    val subject: String, val fromName: String, val from: String, val to: String, val cc: String,
    val date: Long, val unread: Boolean, val star: Boolean, val important: Boolean, val answered: Boolean,
    val attachments: Boolean, val preview: String, val raw: Boolean, val size: Long, val role: Role,
) {
    val sender get() = fromName.ifBlank { from }
}

data class Conversation(val acc: Long, val thread: String, val msgs: List<Msg>) {
    val key get() = "$acc|$thread"
    val latest get() = msgs.first()
    val unread get() = msgs.any { it.unread }
    val star get() = msgs.any { it.star }
    val important get() = msgs.any { it.important }
    val attachments get() = msgs.any { it.attachments }
    val subject get() = msgs.last().subject.ifBlank { "(sans objet)" }
    val senders get() = msgs.reversed().map { it.sender }.distinct().joinToString(", ")
}

data class SmartMailbox(val name: String, val query: String) {
    val colorKey get() = "smart:$name"
    val onlyUnread get() = Query.normalize(query).split(" ").any { it.equals("is:unread", true) }
}

sealed interface Source {
    data class InFolder(val id: Long) : Source
    /** Les boîtes de réception de tous les comptes. */
    data object Inboxes : Source
    /** Les mêmes, ouvertes sur les non lus. */
    data object Unified : Source
    data object Parcels : Source
    data class Smart(val box: SmartMailbox) : Source
    data class Search(val query: String) : Source
    /** Une boîte qui réunit les comptes, limitée à un seul. */
    data class Within(val acc: Long, val whole: Source) : Source

    val base get() = if (this is Within) whole else this
}

enum class ListFilter { ALL, UNREAD, STARRED, IMPORTANT }

enum class OpType { READ, UNREAD, STAR, UNSTAR, IMPORTANT, UNIMPORTANT, MOVE, DELETE }

data class Op(val id: Long, val acc: Long, val folder: Long, val uid: Long, val msg: Long, val type: OpType, val arg: String)

/** L'adresse telle qu'on la compare, ou null si ce n'en est pas une. Accepte aussi « Nom <adresse> ». */
fun addressKey(s: String): String? = s.substringAfterLast('<').substringBefore('>').trim().lowercase().takeIf { Regex("[^\\s@<>,;]+@[^\\s@<>,;]+\\.[^\\s@<>,;.]+").matches(it) }

private val marks = Regex("\\p{Mn}+")
fun String.fold(): String = Normalizer.normalize(this, Normalizer.Form.NFD).replace(marks, "").lowercase()
