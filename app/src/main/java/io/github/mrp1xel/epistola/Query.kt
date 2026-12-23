// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

/** Syntaxe de recherche de Geary : mots, "phrases", from:, to:, subject:, body:, attachment:, is:… */
object Query {
    private val ops = mapOf(
        "from" to "from", "de" to "from", "to" to "to", "a" to "to", "cc" to "cc", "subject" to "subject",
        "objet" to "subject", "sujet" to "subject", "body" to "body", "corps" to "body",
        "attachment" to "attachment", "attachments" to "attachment", "piece" to "attachment", "is" to "is", "est" to "is",
    )
    private val space = Regex("\\b([A-Za-z_-]+):\\s+(?=\\S)")
    private val term = Regex("(?:([\\p{L}_-]+):)?(?:\"([^\"]*)\"|(\\S+))")

    fun normalize(q: String) = q.trim().replace(space, "$1:")

    /** Condition SQL et ses arguments, sur la table des messages (alias m). */
    fun toSql(query: String): Pair<String, List<String>> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        fun like(v: String) = "%" + v.fold().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        fun col(vararg cols: String, v: String) {
            where += cols.joinToString(" OR ", "(", ")") { "m.$it LIKE ? ESCAPE '\\'" }
            cols.forEach { _ -> args += like(v) }
        }
        for (m in term.findAll(normalize(query))) {
            val op = ops[m.groupValues[1].fold()]
            val value = m.groupValues[2].ifEmpty { m.groupValues[3] }
            if (value.isEmpty()) continue
            when (op) {
                "from" -> col("nfrom", v = value)
                "to" -> col("nto", "ncc", v = value)
                "cc" -> col("ncc", v = value)
                "subject" -> col("nsubj", v = value)
                "body" -> col("nbody", v = value)
                "attachment" -> col("natt", v = value)
                "is" -> when (value.fold()) {
                    "unread", "non-lu" -> where += "m.unread=1"
                    "read", "lu" -> where += "m.unread=0"
                    "starred", "suivi" -> where += "m.star=1"
                    "important" -> where += "m.imp=1"
                    else -> col("nsubj", "nbody", v = m.value)
                }
                else -> col("nfrom", "nto", "ncc", "nsubj", "nbody", "natt", v = if (m.groupValues[1].isEmpty()) value else m.value)
            }
        }
        return (if (where.isEmpty()) "1=1" else where.joinToString(" AND ")) to args
    }
}
