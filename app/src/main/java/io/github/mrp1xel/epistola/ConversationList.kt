// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.roundToInt

fun shortDate(t: Long): String {
    val now = Calendar.getInstance(); val c = Calendar.getInstance().apply { timeInMillis = t }
    fun f(p: String) = SimpleDateFormat(p, Locale.FRENCH).format(Date(t))
    fun day(x: Calendar) = (x.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    val days = ((day(now) - day(c)) / 86400000.0).roundToInt()
    return when { days == 0 -> f("HH:mm"); days == 1 -> "Hier"; days in 2..6 -> f("EEEE"); c[Calendar.YEAR] == now[Calendar.YEAR] -> f("d MMM"); else -> f("dd/MM/yyyy") }
}

/** Une ligne ajoutée tout en haut reste visible si on était déjà en haut de la liste. */
@Composable fun StayOnTop(list: androidx.compose.foundation.lazy.LazyListState, first: String?) {
    val last = remember { arrayOf(first) }
    if (last[0] != first) {
        last[0] = first
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { if (list.firstVisibleItemIndex == 0 && !list.isScrollInProgress) list.requestScrollToItem(0) }
    }
}

@Composable fun ConversationList(vm: MainViewModel, modifier: Modifier, menu: (() -> Unit)?, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(vm.source, vm.filter) { list.scrollToItem(0) }
    Column(modifier.background(MaterialTheme.colorScheme.surface)) {
        if (vm.selection.isNotEmpty()) SelectionBar(vm, askDelete, askMove)
        else Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (menu != null) IconButton(menu) { Icon(Icons.Outlined.Menu, "Dossiers") }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(vm.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (vm.merged) "Tous les comptes" else vm.accounts?.firstOrNull { it.id == vm.folder?.acc }?.email ?: "", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (vm.source != Source.Parcels) FilterBar(vm)
        }
        SearchField(vm)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Conversations(vm, list, Modifier.weight(1f).fillMaxWidth()) { ConversationRow(vm, it, askDelete) }
    }
}

/** Les conversations, ou les colis, avec « tirer pour actualiser ». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Conversations(vm: MainViewModel, list: androidx.compose.foundation.lazy.LazyListState, modifier: Modifier, bottom: androidx.compose.ui.unit.Dp = 0.dp, phone: Boolean = false, row: @Composable (Conversation) -> Unit) {
    val convs = vm.conversations
    StayOnTop(list, convs.firstOrNull()?.key)
    // Charge la suite en bas de liste, ou quand le filtre ne laisse presque rien
    LaunchedEffect(list, vm.source, vm.filter) {
        fun near() = (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= vm.conversations.size - 15
        snapshotFlow { near() && vm.hasMore }.collect { while (it && near() && vm.hasMore) { vm.loadMore(); delay(1500) } }
    }
    val st by vm.engine.status.collectAsState()
    var pulling by remember { mutableStateOf(false) }
    LaunchedEffect(pulling) { if (pulling) { delay(700); while (vm.engine.status.value.values.any { it == Status.Busy }) delay(200); pulling = false } }
    PullToRefreshBox(pulling, { pulling = true; vm.refresh(vm.merged) }, modifier) {
        if (vm.source == Source.Parcels) ParcelsPane(vm, list, phone)
        else LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = bottom)) {
            items(convs, key = { it.key }) { row(it) }
            if (convs.isEmpty()) item {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (st.values.any { it == Status.Busy }) "Chargement…" else if (vm.source?.base is Source.Search) "Aucun résultat dans les messages téléchargés" else "Aucune conversation",
                        Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable private fun FilterBar(vm: MainViewModel) {
    Row(Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f))) {
        @Composable fun b(f: ListFilter, i: ImageVector, d: String, tint: Color) = Box(
            Modifier.size(38.dp).background(if (vm.filter == f) MaterialTheme.colorScheme.primaryContainer else Color.Transparent).clickable { vm.changeFilter(f) }, contentAlignment = Alignment.Center
        ) { Icon(i, d, Modifier.size(20.dp), tint = tint) }
        val c = LocalContentColor.current
        b(ListFilter.ALL, Icons.Outlined.Mail, "Tous", c); b(ListFilter.UNREAD, Icons.Outlined.MarkEmailUnread, "Non lus", c)
        b(ListFilter.STARRED, Icons.Filled.Star, "Suivis", STAR); b(ListFilter.IMPORTANT, Icons.Outlined.PriorityHigh, "Importants", IMPORTANT)
    }
}

@Composable fun SearchField(vm: MainViewModel, phone: Boolean = false) {
    androidx.compose.foundation.text.BasicTextField(vm.search, { vm.type(it) }, Modifier.fillMaxWidth().padding(start = if (phone) 16.dp else 12.dp, end = if (phone) 16.dp else 12.dp, bottom = 8.dp).height(if (phone) 46.dp else 40.dp)
        .background(if (phone) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface.copy(alpha = .06f), RoundedCornerShape(if (phone) 23.dp else 10.dp)).padding(horizontal = if (phone) 16.dp else 10.dp), singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = LocalContentColor.current), cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { inner -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) { if (vm.search.isEmpty()) Text("Rechercher (from:, subject:, is:unread…)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis); inner() }
            if (vm.search.isNotEmpty()) Icon(Icons.Outlined.Close, "Effacer", Modifier.size(20.dp).clickable { vm.type("") })
        } })
}

@Composable fun SelectionBar(vm: MainViewModel, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit) {
    val t = vm.targets(null)
    Row(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ vm.selection.clear() }) { Icon(Icons.Outlined.Close, "Quitter la sélection") }
        Text("${t.size}", Modifier.weight(1f), fontWeight = FontWeight.Bold)
        if (t.isNotEmpty()) Actions(vm, t, askDelete, askMove)
    }
}

/** Les actions communes à la sélection et à la conversation ouverte. */
@Composable fun Actions(vm: MainViewModel, t: List<Conversation>, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit, round: Boolean = false, print: (() -> Unit)? = null) {
    @Composable fun button(f: () -> Unit, icon: @Composable () -> Unit) = if (round) RoundButton(f, icon) else IconButton(f, content = icon)
    val inTrash = t.all { c -> c.msgs.all { it.role == Role.TRASH || it.role == Role.JUNK || it.role == Role.DRAFTS } }
    if (t.any { vm.canArchive(it) }) button({ vm.archive(t) }) { Icon(Icons.Outlined.Archive, "Archiver") }
    if (inTrash || t.any { !vm.canTrash(it) }) button({ askDelete(t) }) { Icon(Icons.Outlined.DeleteForever, "Supprimer définitivement") }
    else button({ vm.trash(t) }) { Icon(Icons.Outlined.Delete, "Mettre à la corbeille") }
    val star = t.all { it.star }; val imp = t.all { it.important }; val unread = t.any { it.unread }
    button({ vm.setStar(t, !star) }) { if (star) Icon(Icons.Filled.Star, "Retirer l'étoile", tint = STAR) else Icon(Icons.Outlined.StarOutline, "Suivre") }
    var open by remember { mutableStateOf(false) }
    Box {
        button({ open = true }) { Icon(Icons.Outlined.MoreVert, "Plus d'actions") }
        DropdownMenu(open, { open = false }) {
            @Composable fun item(l: String, i: ImageVector, a: () -> Unit) = DropdownMenuItem({ Text(l) }, { open = false; a() }, leadingIcon = { Icon(i, null) })
            item(if (unread) "Marquer comme lu" else "Marquer comme non lu", if (unread) Icons.Outlined.Drafts else Icons.Outlined.MarkEmailUnread) { vm.setRead(t, unread) }
            item(if (imp) "Retirer le tag Important" else "Marquer comme important", Icons.Outlined.PriorityHigh) { vm.setImportant(t, !imp) }
            if (t.map { it.acc }.distinct().size == 1) item("Déplacer vers…", Icons.AutoMirrored.Outlined.DriveFileMove) { askMove(t) }
            if (!inTrash && t.all { vm.roleFolder(it.acc, Role.JUNK) != null }) item("Signaler comme spam", Icons.Outlined.Report) { vm.junk(t) }
            t.singleOrNull()?.let { c -> vm.senderOf(c)?.let { a ->
                val on = a in vm.prefs.accepted
                item(if (on) "Ne plus toujours accepter cet expéditeur" else "Toujours accepter cet expéditeur", if (on) Icons.Outlined.RemoveModerator else Icons.Outlined.VerifiedUser) { vm.accept(a, !on, c.msgs.filter { addressKey(it.from) == a }.map { it.id }.toSet()) }
            } }
            if (print != null) item("Imprimer", Icons.Outlined.Print, print)
        }
    }
}

/** Glisser vers la droite archive, vers la gauche met à la corbeille. */
@Composable fun Swipeable(vm: MainViewModel, c: Conversation, bg: Color, askDelete: (List<Conversation>) -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(1) }
    val archive = vm.canArchive(c)
    val forever = c.msgs.all { it.role == Role.TRASH || it.role == Role.JUNK || it.role == Role.DRAFTS } || !vm.canTrash(c)
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        if (offset.value != 0f) {
            val right = offset.value > 0
            Box(Modifier.matchParentSize().background(if (right) Color(0xFF26A269) else Color(0xFFC01C28)).padding(horizontal = 24.dp), contentAlignment = if (right) Alignment.CenterStart else Alignment.CenterEnd) {
                Icon(if (right) Icons.Outlined.Archive else if (forever) Icons.Outlined.DeleteForever else Icons.Outlined.Delete, null, tint = Color.White)
            }
        }
        Column(Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }.background(bg)
            .draggable(rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceIn(-width.toFloat(), if (archive) width.toFloat() else 0f)) } }, Orientation.Horizontal,
                onDragStopped = {
                    val o = offset.value
                    if (abs(o) > width * .35f) {
                        if (o < 0 && forever) { offset.animateTo(0f); askDelete(listOf(c)) }
                        else { offset.animateTo(if (o > 0) width.toFloat() else -width.toFloat()); if (o > 0) vm.archive(listOf(c)) else vm.trash(listOf(c)); delay(900); offset.snapTo(0f) }
                    } else offset.animateTo(0f)
                }), content = content)
    }
}

/** L'autre personne : le destinataire pour ce que l'on a écrit. */
val Conversation.who get() = if (msgs.all { it.role == Role.SENT || it.role == Role.DRAFTS }) "À : " + latest.to.replace(Regex("\\s*<[^>]*>"), "").replace("\"", "") else senders

/** Le compte d'une conversation, dans une boîte qui en réunit plusieurs. */
@Composable fun AccountTag(vm: MainViewModel, c: Conversation) {
    if (!vm.merged || (vm.accounts?.size ?: 0) < 2) return
    val a = vm.accounts?.firstOrNull { it.id == c.acc }
    Text(a?.name ?: "", Modifier.background(accountColor(a), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp).widthIn(max = 90.dp), color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.width(6.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun ConversationRow(vm: MainViewModel, c: Conversation, askDelete: (List<Conversation>) -> Unit) {
    val selected = c.key in vm.selection
    val active = selected || (vm.selection.isEmpty() && vm.openKey == c.key)
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Swipeable(vm, c, MaterialTheme.colorScheme.surface, askDelete) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp).clip(RoundedCornerShape(10.dp)).background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
            .combinedClickable(onLongClick = { if (selected) vm.selection.remove(c.key) else vm.selection.add(c.key) }) {
                if (vm.selection.isEmpty()) vm.open(c) else if (selected) vm.selection.remove(c.key) else vm.selection.add(c.key)
            }.height(IntrinsicSize.Min)) {
            if (vm.merged) Box(Modifier.width(4.dp).fillMaxHeight().background(accountColor(vm.accounts?.firstOrNull { it.id == c.acc })))
            CompositionLocalProvider(LocalContentColor provides fg) {
                Column(Modifier.width(34.dp).padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { if (c.unread) Box(Modifier.size(10.dp).background(if (active) fg else MaterialTheme.colorScheme.primary, CircleShape)) }
                    Icon(if (c.star) Icons.Filled.Star else Icons.Outlined.StarOutline, if (c.star) "Retirer l'étoile" else "Suivre", Modifier.size(28.dp).clip(CircleShape).clickable { vm.setStar(listOf(c), !c.star) }.padding(4.dp),
                        tint = if (c.star) STAR else fg.copy(alpha = .3f))
                    Icon(Icons.Outlined.PriorityHigh, if (c.important) "Retirer le tag Important" else "Marquer comme important", Modifier.size(28.dp).clip(CircleShape).clickable { vm.setImportant(listOf(c), !c.important) }.padding(5.dp),
                        tint = if (c.important) (if (active) fg else IMPORTANT) else fg.copy(alpha = .3f))
                }
                Column(Modifier.weight(1f).padding(top = 7.dp, bottom = 8.dp, end = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AccountTag(vm, c)
                        Text(c.who, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.attachments) Icon(Icons.Outlined.AttachFile, "Pièce jointe", Modifier.size(16.dp))
                        Text(shortDate(c.latest.date), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = .7f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.subject, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.msgs.size > 1) Pill("${c.msgs.size}", fg.copy(alpha = .12f), fg)
                    }
                    val parcel = vm.parcels.of(c)
                    if (parcel != null) ParcelPill(parcel) else Text(c.latest.preview.trim(), style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = if (active) .85f else .65f), minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
    }
}
