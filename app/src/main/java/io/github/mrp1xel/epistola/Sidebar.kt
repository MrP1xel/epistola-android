// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LabelImportant
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.abs

fun Role.icon(): ImageVector = when (this) {
    Role.INBOX -> Icons.Outlined.Inbox; Role.DRAFTS -> Icons.Outlined.Drafts; Role.SENT -> Icons.AutoMirrored.Outlined.Send; Role.TRASH -> Icons.Outlined.Delete
    Role.JUNK -> Icons.Outlined.Report; Role.ARCHIVE -> Icons.Outlined.Archive; Role.ALL -> Icons.Outlined.AllInbox; Role.STARRED -> Icons.Outlined.StarOutline
    Role.IMPORTANT -> Icons.AutoMirrored.Outlined.LabelImportant; Role.NONE -> Icons.Outlined.Folder
}

/** Une ligne de la colonne de gauche. [group] : les lignes parmi lesquelles elle peut être déplacée ; [block] : son bloc dans ce groupe. */
private class Row(
    val key: String, val kind: Kind, val title: String, val level: Int = 0, val icon: ImageVector? = null, val colorKey: String? = null,
    val source: Source? = null, val total: Int = 0, val unread: Int = 0, val group: String? = null, val block: String? = null,
    val account: Account? = null, val smart: SmartMailbox? = null, val children: Boolean = false,
)
private enum class Kind { SECTION, ACCOUNT, ENTRY, SMART_HEADER }

/** Les dossiers de tous les comptes. Sur un téléphone, seulement ceux du compte [only], sans titre. */
@Composable fun Sidebar(vm: MainViewModel, modifier: Modifier, onPick: () -> Unit, onSettings: () -> Unit, only: Account? = null, phone: Boolean = false) {
    val accounts = if (only != null) listOf(only) else vm.accounts.orEmpty()
    val closed = remember { mutableStateMapOf<String, Boolean>() }
    var menu by remember { mutableStateOf<String?>(null) }
    var coloring by remember { mutableStateOf<Row?>(null) }
    var editing by remember { mutableStateOf<Pair<Int, SmartMailbox>?>(null) }
    val boxes = vm.prefs.smartMailboxes.value

    val rows = buildList {
        if (accounts.size > 1) {
            add(Row("inboxes", Kind.SECTION, "Boîtes de réception"))
            if (closed["inboxes"] != true) for (a in accounts) vm.roleFolder(a.id, Role.INBOX)?.let {
                add(Row("in${it.id}", Kind.ENTRY, a.name, 1, Role.INBOX.icon(), it.colorKey, Source.InFolder(it.id), unread = it.unread, account = a))
            }
        }
        for (a in accounts) {
            if (only == null) add(Row("a${a.id}", Kind.ACCOUNT, a.name, group = "accounts", block = "${a.id}", account = a))
            if (closed["a${a.id}"] == true) continue
            val all = vm.folders.filter { it.acc == a.id }
            val paths = all.map { it.path }.toSet()
            fun parentOf(f: Folder) = f.parent.takeIf { it in paths } ?: ""
            fun level(parent: String, depth: Int) {
                for (f in all.filter { parentOf(it) == parent }) {
                    // « [Gmail] » n'est qu'un conteneur : ses dossiers remontent d'un niveau
                    if (!f.selectable && f.name in listOf("[Gmail]", "[Google Mail]")) { level(f.path, depth); continue }
                    val kids = all.any { parentOf(it) == f.path }
                    val key = "f${f.id}"
                    add(Row(key, Kind.ENTRY, f.title, depth, f.role.icon(), f.colorKey, if (f.selectable) Source.InFolder(f.id) else null, unread = f.unread,
                        group = "folders:${a.id}:$parent", block = "${f.id}", account = a, children = kids))
                    if (kids && closed[key] != true) level(f.path, depth + 1)
                }
            }
            level("", 1)
        }
        if (accounts.isNotEmpty()) {
            add(Row("smart", Kind.SMART_HEADER, "Boîtes intelligentes"))
            if (closed["smart"] != true) {
                val inboxes = vm.folders.filter { it.role == Role.INBOX }
                add(Row("unified", Kind.ENTRY, "Tous les non lus", 1, Icons.Outlined.MarkEmailUnread, "smart:__unified_unread__", Source.Unified, unread = inboxes.sumOf { it.unread }))
                add(Row("parcels", Kind.ENTRY, "Colis", 1, Icons.Outlined.LocalShipping, "smart:__parcels__", Source.Parcels, total = vm.parcels.active.size))
                boxes.forEachIndexed { i, b ->
                    val n = vm.smartCounts[b.name] ?: (0 to 0)
                    add(Row("s$i:${b.name}", Kind.ENTRY, b.name, 1, when { b.onlyUnread -> Icons.Outlined.MarkEmailUnread; "is:starred" in b.query -> Icons.Outlined.StarOutline; "is:important" in b.query -> Icons.AutoMirrored.Outlined.LabelImportant; else -> Icons.Outlined.Search },
                        b.colorKey, Source.Smart(b), if (b.onlyUnread) 0 else n.first, n.second, "smart", "$i", smart = b))
                }
            }
        }
    }

    // --- Glisser-déposer après un appui long, dans le même groupe seulement ---
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    var dragged by remember { mutableStateOf<Row?>(null) }
    var target by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // clé de la ligne, au-dessous ?
    val current by rememberUpdatedState(rows)
    StayOnTop(list, rows.firstOrNull()?.key)

    fun blockOf(r: Row, group: String): String? = when {
        r.group == group -> r.block
        group == "accounts" -> r.group?.takeIf { it.startsWith("folders:") }?.split(":")?.get(1)
        else -> null
    }
    fun locate(at: Float) {
        val d = dragged ?: return
        val info = list.layoutInfo.visibleItemsInfo.firstOrNull { at >= it.offset && at < it.offset + it.size }
        val row = current.getOrNull(info?.index ?: -1)
        val block = row?.let { blockOf(it, d.group!!) }
        target = if (info == null || block == null || block == d.block) null else {
            val same = current.withIndex().filter { blockOf(it.value, d.group!!) == block }
            val first = same.first(); val last = same.last()
            val below = if (first.index == last.index) at > info.offset + info.size / 2 else info.index > (first.index + last.index) / 2
            (if (below) last.value.key else first.value.key) to below
        }
    }
    fun drop() {
        val d = dragged; val t = target; dragged = null; target = null
        if (d == null || t == null) return
        val group = d.group!!
        val order = current.filter { it.group == group }.map { it.block!! }.toMutableList()
        val over = blockOf(current.first { it.key == t.first }, group)!!
        order.remove(d.block); order.add(order.indexOf(over) + if (t.second) 1 else 0, d.block!!)
        when {
            group == "accounts" -> vm.orderAccounts(order.map { it.toLong() })
            group == "smart" -> vm.prefs.smartMailboxes.value.let { b -> vm.prefs.saveSmart(order.map { b[it.toInt()] }) }
            else -> vm.orderFolders(order.map { it.toLong() })
        }
    }

    Column(modifier.background(MaterialTheme.colorScheme.background)) {
        if (!phone) Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Epistola", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            IconButton({ vm.refresh(true) }) { Icon(Icons.Outlined.Refresh, "Actualiser") }
            IconButton(onSettings) { Icon(Icons.Outlined.Settings, "Préférences") }
        }
        LazyColumn(Modifier.weight(1f).pointerInput(Unit) {
            // Vu avant les lignes et le défilement (passe Initial), qui garderaient sinon le geste pour eux
            awaitEachGesture {
                val down = awaitFirstDown(false, PointerEventPass.Initial)
                val start = down.position
                val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                        if (c == null || !c.pressed || (c.position - start).getDistance() > viewConfiguration.touchSlop) break
                    }
                    true
                }
                if (early != null) return@awaitEachGesture
                val i = list.layoutInfo.visibleItemsInfo.firstOrNull { start.y >= it.offset && start.y < it.offset + it.size }?.index
                val r = current.getOrNull(i ?: -1)
                if (r == null || (r.colorKey == null && r.group == null)) return@awaitEachGesture
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                dragged = r
                var moved = false; var up = false
                try {
                    while (!up) {
                        val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (abs(c.position.y - start.y) > viewConfiguration.touchSlop) moved = true
                        if (moved && r.group != null) locate(c.position.y)
                        up = !c.pressed
                    }
                    if (up) { if (moved) drop() else if (r.colorKey != null) menu = r.key }
                } finally { dragged = null; target = null }
            }
        }, list, contentPadding = PaddingValues(bottom = 16.dp)) {
            items(rows, key = { it.key }) { r ->
                val line = MaterialTheme.colorScheme.primary
                val mark = target?.takeIf { it.first == r.key }?.second
                Box(Modifier.drawWithContent {
                    drawContent()
                    if (mark != null) { val h = if (mark) size.height - 2f else 2f; drawLine(line, Offset(12f, h), Offset(size.width - 12f, h), 3.dp.toPx()) }
                }.alpha(if (dragged?.key == r.key) .45f else 1f)) {
                    when (r.kind) {
                        Kind.ENTRY -> Entry(vm, r, closed, phone) { if (dragged != null) return@Entry; r.source?.let { vm.select(it); onPick() } ?: run { closed[r.key] = closed[r.key] != true } }
                        else -> Header(vm, r, closed[r.key] == true, { if (dragged == null) closed[r.key] = closed[r.key] != true }) { editing = -1 to SmartMailbox("", vm.search) }
                    }
                    DropdownMenu(menu == r.key, { menu = null }) {
                        DropdownMenuItem({ Text("Couleur…") }, { coloring = r; menu = null }, leadingIcon = { Icon(Icons.Outlined.Palette, null) })
                        if (r.smart != null) {
                            val i = r.block!!.toInt()
                            DropdownMenuItem({ Text("Modifier…") }, { editing = i to r.smart; menu = null }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                            DropdownMenuItem({ Text("Retirer cette boîte") }, {
                                menu = null; vm.prefs.saveSmart(boxes.filterIndexed { k, _ -> k != i }); if (vm.source == r.source) vm.select(Source.Unified)
                            }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                        }
                    }
                }
            }
            if (phone) item(key = "new") { NewFolderLink(vm, only) { editing = -1 to SmartMailbox("", vm.search) } }
        }
    }

    coloring?.let { r ->
        AlertDialog({ coloring = null }, confirmButton = { TextButton({ vm.prefs.setColor(r.colorKey!!, null); coloring = null }) { Text("Par défaut") } },
            dismissButton = { TextButton({ coloring = null }) { Text("Annuler") } }, title = { Text("Couleur de « ${r.title} »") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FOLDER_COLORS.chunked(5).forEach { l -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        l.forEach { c -> Box(Modifier.size(44.dp).clip(CircleShape).background(parseColor(c)).clickable { vm.prefs.setColor(r.colorKey!!, c); coloring = null }) }
                    } }
                }
            })
    }
    editing?.let { (i, b) ->
        var name by remember(b) { mutableStateOf(b.name) }; var query by remember(b) { mutableStateOf(b.query) }
        val taken = boxes.withIndex().any { it.index != i && it.value.name == name.trim() }
        AlertDialog({ editing = null }, title = { Text(if (i < 0) "Nouvelle boîte intelligente" else "Modifier la boîte") },
            confirmButton = { TextButton({
                val n = SmartMailbox(name.trim(), Query.normalize(query))
                vm.prefs.saveSmart(if (i < 0) boxes + n else boxes.mapIndexed { k, o -> if (k == i) n else o }); vm.select(Source.Smart(n)); editing = null
            }, enabled = name.isNotBlank() && query.isNotBlank() && !taken) { Text("Enregistrer") } },
            dismissButton = { TextButton({ editing = null }) { Text("Annuler") } }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true, isError = taken, supportingText = if (taken) { { Text("Ce nom existe déjà") } } else null)
                    OutlinedTextField(query, { query = it }, label = { Text("Recherche") }, singleLine = true, supportingText = { Text("Exemples : from:banque · subject:facture · is:unread · is:starred · is:important") })
                }
            })
    }
}

@Composable private fun Header(vm: MainViewModel, r: Row, closed: Boolean, toggle: () -> Unit, add: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(40.dp).clickable(onClick = toggle).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (closed) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore, if (closed) "Déplier" else "Replier", Modifier.size(20.dp))
        Spacer(Modifier.width(4.dp))
        if (r.kind == Kind.ACCOUNT) { Box(Modifier.size(9.dp).background(accountColor(r.account), CircleShape)); Spacer(Modifier.width(8.dp)) }
        Text(r.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (r.kind == Kind.ACCOUNT) {
            val st by vm.engine.status.collectAsState()
            when (val s = st[r.account!!.id]) {
                Status.Busy -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                is Status.Error -> IconButton({ vm.notice = Notice("${r.title} : ${s.text}") }, Modifier.size(32.dp)) { Icon(Icons.Outlined.CloudOff, s.text, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error) }
                else -> {}
            }
        }
        if (r.kind == Kind.SMART_HEADER) IconButton(add, Modifier.size(36.dp)) { Icon(Icons.Outlined.Add, "Ajouter une boîte intelligente", Modifier.size(20.dp)) }
    }
}

@Composable private fun Entry(vm: MainViewModel, r: Row, closed: MutableMap<String, Boolean>, phone: Boolean, click: () -> Unit) {
    val active = r.source != null && r.source == vm.source
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp).clip(RoundedCornerShape(8.dp))
        .background(if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent).clickable(onClick = click)
        .heightIn(min = if (phone) 48.dp else 40.dp).padding(start = (r.level * 14).dp + 4.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (r.children) Icon(if (closed[r.key] == true) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore, "Sous-dossiers",
            Modifier.size(20.dp).clickable { closed[r.key] = closed[r.key] != true })
        Icon(r.icon!!, null, Modifier.size(20.dp), tint = parseColor(vm.prefs.colors[r.colorKey]))
        Text(r.title, Modifier.weight(1f).padding(horizontal = 10.dp), style = if (phone) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium, fontWeight = if (phone && active) FontWeight.Bold else null, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (r.total > 0) Pill("${r.total}", MaterialTheme.colorScheme.onSurface.copy(alpha = .1f), LocalContentColor.current)
        if (r.unread > 0) { Spacer(Modifier.width(4.dp)); Pill("${r.unread}", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary) }
    }
}

@Composable fun Pill(text: String, bg: Color, fg: Color) = Box(Modifier.background(bg, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp), contentAlignment = Alignment.Center) {
    Text(text, color = fg, style = MaterialTheme.typography.labelMedium)
}
