// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Vrai sur un téléphone, dans les deux sens, et dans une fenêtre étroite sur tablette. */
@Composable fun isPhone() = LocalConfiguration.current.smallestScreenWidthDp < 600

private enum class Tab(val label: String, val icon: ImageVector) {
    INBOX("Réception", Icons.Outlined.Inbox), UNREAD("Non lus", Icons.Outlined.MarkEmailUnread), STARRED("Suivis", Icons.Outlined.StarOutline), FOLDERS("Dossiers", Icons.Outlined.GridView)
}

/** L'interface du téléphone : un écran à la fois, et les onglets sous le pouce. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun Phone(vm: MainViewModel, settings: () -> Unit, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit) {
    var folders by rememberSaveable { mutableStateOf(false) }
    // Gardé ici pour retrouver sa place dans la liste après avoir lu un email
    val list = rememberLazyListState()
    val shown = remember { arrayOf<Any?>(null) }
    LaunchedEffect(vm.source, vm.filter) { val now = vm.source to vm.filter; if (shown[0] != null && shown[0] != now) list.scrollToItem(0); shown[0] = now }

    val starred = vm.prefs.smartMailboxes.value.firstOrNull { Query.normalize(it.query) == "is:starred" } ?: SmartMailbox("Suivis", "is:starred")
    val home = vm.folder?.role == Role.INBOX || vm.source == Source.Inboxes
    val base = vm.source?.base
    val tab = when { folders -> Tab.FOLDERS; base == Source.Unified -> Tab.UNREAD; base == Source.Smart(starred) -> Tab.STARRED; home || base is Source.Search -> Tab.INBOX; else -> Tab.FOLDERS }
    fun go(t: Tab) {
        if (t == Tab.FOLDERS) { vm.selection.clear(); vm.close(); folders = true; return }
        folders = false
        when (t) { Tab.INBOX -> vm.goHome(); Tab.UNREAD -> vm.select(vm.scoped(Source.Unified)); else -> vm.select(vm.scoped(Source.Smart(starred))) }
    }

    BackHandler(vm.selection.isNotEmpty() || vm.openKey != null || folders || !home) {
        when {
            vm.selection.isNotEmpty() -> vm.selection.clear()
            vm.openKey != null -> vm.close()
            folders -> folders = false
            base is Source.Search -> vm.type("")
            else -> vm.goHome()
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).imePadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                vm.openKey != null -> PhoneReader(vm, askDelete, askMove)
                folders -> PhoneFolders(vm, settings) { folders = false }
                else -> PhoneList(vm, list, tab != Tab.FOLDERS, settings, askDelete, askMove)
            }
        }
        if (!WindowInsets.isImeVisible) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding().height(62.dp)) {
            for (t in Tab.entries) {
                val c = if (t == tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                Column(Modifier.weight(1f).fillMaxHeight().clickable { go(t) }, Arrangement.Center, Alignment.CenterHorizontally) {
                    Icon(t.icon, null, Modifier.size(24.dp), tint = c)
                    Text(t.label, color = c, style = MaterialTheme.typography.labelSmall, fontWeight = if (t == tab) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
                }
            }
        }
    }
}

@Composable fun RoundButton(onClick: () -> Unit, icon: @Composable () -> Unit) =
    FilledIconButton(onClick, Modifier.padding(horizontal = 1.dp).size(44.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface), content = icon)

@Composable private fun Title(vm: MainViewModel, text: String, settings: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val st by vm.engine.status.collectAsState()
        RoundButton({ vm.refresh(true) }) { if (st.values.any { it == Status.Busy }) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.Refresh, "Actualiser") }
        RoundButton(settings) { Icon(Icons.Outlined.Settings, "Préférences") }
    }

// --- Liste ---

@Composable private fun PhoneList(vm: MainViewModel, list: LazyListState, pick: Boolean, settings: () -> Unit, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit) = Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        if (vm.selection.isNotEmpty()) SelectionBar(vm, askDelete, askMove) else {
            Title(vm, vm.title, settings)
            if (pick) AccountPill(vm)
        }
        SearchField(vm, true)
        if (vm.source != Source.Parcels) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 10.dp), Arrangement.spacedBy(8.dp)) {
            val n = vm.unreadCount
            for ((f, label) in listOf(ListFilter.ALL to "Tous", ListFilter.UNREAD to if (n > 0) "Non lus · $n" else "Non lus", ListFilter.STARRED to "★ Suivis", ListFilter.IMPORTANT to "! Importants")) {
                val on = vm.filter == f
                Box(Modifier.height(36.dp).clip(CircleShape).background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface).clickable { vm.changeFilter(f) }.padding(horizontal = 14.dp), Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Conversations(vm, list, Modifier.weight(1f).fillMaxWidth(), 88.dp, true) { PhoneRow(vm, it, askDelete) }
    }
    if (vm.selection.isEmpty()) ExtendedFloatingActionButton({ Text("Nouvel email", fontWeight = FontWeight.Bold) }, { Icon(Icons.Outlined.Edit, null) }, { vm.newMail() }, Modifier.align(Alignment.BottomEnd).padding(16.dp),
        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable private fun PhoneRow(vm: MainViewModel, c: Conversation, askDelete: (List<Conversation>) -> Unit) {
    val selected = c.key in vm.selection
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    fun toggle() { if (selected) vm.selection.remove(c.key) else vm.selection.add(c.key) }
    Swipeable(vm, c, MaterialTheme.colorScheme.background, askDelete) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .combinedClickable(onLongClick = ::toggle) { if (vm.selection.isEmpty()) vm.open(c) else toggle() }.padding(horizontal = 10.dp, vertical = 9.dp)) {
            CompositionLocalProvider(LocalContentColor provides fg) {
                Avatar(c.who.removePrefix("À : "), c.latest.from, 40.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (c.unread) Box(Modifier.padding(end = 6.dp).size(8.dp).background(if (selected) fg else MaterialTheme.colorScheme.primary, CircleShape))
                        AccountTag(vm, c)
                        Text(c.who, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.attachments) Icon(Icons.Outlined.AttachFile, "Pièce jointe", Modifier.size(16.dp))
                        if (c.important) Icon(Icons.Outlined.PriorityHigh, "Important", Modifier.size(16.dp), tint = if (selected) fg else IMPORTANT)
                        if (c.star) Icon(Icons.Filled.Star, "Suivi", Modifier.size(16.dp), tint = STAR)
                        Text(shortDate(c.latest.date), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = .7f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.subject, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = if (c.unread) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.msgs.size > 1) Pill("${c.msgs.size}", if (selected) fg else fg.copy(alpha = .1f), if (selected) MaterialTheme.colorScheme.primary else fg)
                    }
                    val parcel = vm.parcels.of(c)
                    if (parcel != null) ParcelPill(parcel)
                    else Text(c.latest.preview.trim(), style = MaterialTheme.typography.bodyMedium, color = fg.copy(alpha = if (selected) .85f else .65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
    }
}

// --- Choix du compte ---

/** L'adresse dont on voit les emails ; la toucher en fait choisir une autre. */
@Composable private fun AccountPill(vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    val a = vm.shownAccount
    Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
        .clickable(onClickLabel = "Changer de compte") { open = true }.heightIn(min = 46.dp).padding(start = 8.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        AccountDot(a, 30.dp)
        Text(a?.email ?: "Tous les comptes", Modifier.weight(1f, fill = false).padding(start = 10.dp, end = 4.dp), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Outlined.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
    }
    if (open) AccountSheet(vm, a) { open = false }
}

/** Rond à la couleur du compte ; gris pour tous. */
@Composable private fun AccountDot(a: Account?, size: Dp) = Box(Modifier.size(size).background(if (a == null) Color(0xFF6F7885) else accountColor(a), CircleShape), Alignment.Center) {
    if (a == null) Icon(Icons.Outlined.Menu, null, Modifier.size(size * .5f), tint = Color.White)
    else Text(a.email.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, style = if (size < 36.dp) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AccountSheet(vm: MainViewModel, current: Account?, close: () -> Unit) {
    val accounts = vm.accounts.orEmpty()
    val state = rememberModalBottomSheetState(true); val scope = rememberCoroutineScope()
    fun unread(a: Account) = vm.roleFolder(a.id, Role.INBOX)?.unread ?: 0
    ModalBottomSheet(close, sheetState = state, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 16.dp)) {
            Text("Choisir un compte", Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("La liste et les dossiers suivront le compte choisi.", Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 14.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            @Composable fun line(a: Account?, title: String, text: String, n: Int) {
                val on = a?.id == current?.id
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .clickable { vm.choose(a); scope.launch { state.hide() }.invokeOnCompletion { close() } }.padding(horizontal = 10.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    AccountDot(a, 42.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (n > 0) Pill("$n", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
                    if (on) Icon(Icons.Outlined.Check, "Choisi", Modifier.padding(start = 10.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (accounts.size > 1) line(null, "Tous les comptes", "Boîte unifiée", accounts.sumOf { unread(it) })
            for (a in accounts) line(a, a.email, if (a.id == current?.id) "Compte actif" else unread(a).let { if (it == 0) "Aucun non lu" else if (it == 1) "1 non lu" else "$it non lus" }, unread(a))
        }
    }
}

// --- Lecture ---

@Composable private fun PhoneReader(vm: MainViewModel, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit) = Column(Modifier.fillMaxSize()) {
    val c = vm.conversations.firstOrNull { it.key == vm.openKey }
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val thread = vm.thread
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        IconButton({ vm.close() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Retour") }
        Spacer(Modifier.weight(1f))
        if (c != null) Actions(vm, listOf(c), askDelete, askMove, true) {
            scope.launch { try { print(ctx, vm, thread) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { vm.notice = Notice("Impression impossible : ${explain(e)}") } }
        }
    }
    Messages(vm, Modifier.weight(1f).fillMaxWidth(), true) {
        if (thread.isNotEmpty()) Column(Modifier.padding(horizontal = 4.dp)) {
            Text(thread.first().subject.ifBlank { "(sans objet)" }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text((if (thread.size == 1) "1 message" else "${thread.size} messages") + " · " + (vm.accounts?.firstOrNull { it.id == thread.first().acc }?.email ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    // Répond au dernier message reçu ou envoyé, jamais à un brouillon
    val last = thread.lastOrNull { it.role != Role.DRAFTS } ?: return@Column
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        @Composable fun b(label: String, icon: ImageVector, main: Boolean, mode: Mode) = Button({ vm.reply(last, mode) }, Modifier.weight(if (main) 1.2f else 1f).height(48.dp), contentPadding = PaddingValues(horizontal = 6.dp),
            colors = if (main) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface)) {
            Icon(icon, null, Modifier.size(18.dp)); Text(" $label", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        b("Répondre", Icons.AutoMirrored.Outlined.Reply, true, Mode.REPLY)
        b("À tous", Icons.AutoMirrored.Outlined.ReplyAll, false, Mode.REPLY_ALL)
        b("Transférer", Icons.AutoMirrored.Outlined.Forward, false, Mode.FORWARD)
    }
}

// Android lit la page pendant l'impression : elle ne doit pas être libérée avant
private var printing: WebView? = null

/** Imprime la conversation, sans charger les images distantes. */
private suspend fun print(ctx: Context, vm: MainViewModel, thread: List<Msg>) {
    if (thread.isEmpty()) return
    fun esc(s: String) = android.text.TextUtils.htmlEncode(s)
    val date = DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT, Locale.FRENCH)
    val title = thread.first().subject.ifBlank { "(sans objet)" }
    val body = StringBuilder()
    for (m in thread.filter { it.role != Role.DRAFTS }.ifEmpty { thread }) {
        val p = vm.engine.body(m)
        body.append("<hr><p><b>${esc(m.sender)}</b> &lt;${esc(m.from)}&gt;<br>${date.format(Date(m.date))}<br>À : ${esc(p.to)}</p>").append(Mime.sanitize(p.html ?: Mime.plainToHtml(p.text)))
    }
    printing = WebView(ctx).apply {
        settings.apply { javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true }
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView, url: String?) {
                (ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(title, v.createPrintDocumentAdapter(title), PrintAttributes.Builder().build())
            }
        }
        loadDataWithBaseURL(null, "<!DOCTYPE html><meta charset=utf-8><style>body{font:14px/1.5 sans-serif;overflow-wrap:break-word}img{max-width:100%}</style><h2>${esc(title)}</h2>$body", "text/html", "utf-8", null)
    }
}

// --- Dossiers ---

@Composable private fun PhoneFolders(vm: MainViewModel, settings: () -> Unit, done: () -> Unit) = Column(Modifier.fillMaxSize()) {
    Title(vm, "Epistola", settings)
    val accounts = vm.accounts.orEmpty()
    val a = vm.chosen
    var open by remember { mutableStateOf(false) }
    Row(Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).clickable { open = true }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        AccountDot(a, 42.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(a?.email ?: "Tous les comptes", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val n = accounts.filter { a == null || it.id == a.id }.sumOf { vm.roleFolder(it.id, Role.INBOX)?.unread ?: 0 }
            val st by vm.engine.status.collectAsState()
            val e = a?.let { st[it.id] } as? Status.Error
            Text(e?.text ?: ((if (n == 0) "Aucun non lu" else if (n == 1) "1 non lu" else "$n non lus") + if (accounts.size > 1) " · toucher pour changer de compte" else ""), style = MaterialTheme.typography.bodySmall,
                color = if (e != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Outlined.ArrowDropDown, "Changer de compte")
    }
    if (open) AccountSheet(vm, a) { open = false }
    Sidebar(vm, Modifier.weight(1f).fillMaxWidth(), done, settings, a, true)
}

/** « Nouveau dossier ou boîte intelligente », en bas des dossiers. */
@Composable fun NewFolderLink(vm: MainViewModel, account: Account?, smart: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf<String?>(null) }
    val line = MaterialTheme.colorScheme.outline
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp)) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { if (account == null) smart() else menu = true }.drawDashed(line).heightIn(min = 48.dp), Alignment.Center) {
            Text(if (account == null) "Nouvelle boîte intelligente" else "Nouveau dossier ou boîte intelligente", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Nouveau dossier") }, { menu = false; name = "" }, leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null) })
            DropdownMenuItem({ Text("Nouvelle boîte intelligente") }, { menu = false; smart() }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
        }
    }
    if (account != null) name?.let { n ->
        val bad = n.any { it in "/\\%*" || it.isISOControl() }
        AlertDialog({ name = null }, { TextButton({ vm.createFolder(account, n.trim()); name = null }, enabled = n.isNotBlank() && !bad) { Text("Créer") } }, dismissButton = { TextButton({ name = null }) { Text("Annuler") } },
            title = { Text("Nouveau dossier") }, text = { OutlinedTextField(n, { name = it }, label = { Text("Nom") }, singleLine = true, isError = bad, supportingText = { Text(if (bad) "Les signes / \\ % et * ne sont pas acceptés" else "Dans ${account.email}") }) })
    }
}

private fun Modifier.drawDashed(color: Color) = drawBehind {
    drawRoundRect(color, cornerRadius = CornerRadius(14.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))))
}
