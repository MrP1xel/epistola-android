// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm by viewModels<MainViewModel>()
    private var pending by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.webkit.CookieManager.getInstance().setAcceptCookie(false)
        if (savedInstanceState == null) pending = intent
        setContent {
            val p = currentPalette(vm.prefs)
            LaunchedEffect(p) {
                val t = android.graphics.Color.TRANSPARENT
                val s = if (p.dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t); enableEdgeToEdge(s, s)
                window.decorView.setBackgroundColor(p.bg.toArgb())
            }
            EpistolaTheme(vm.prefs) { Main(vm) }
            LaunchedEffect(pending, vm.accounts) { val i = pending; if (i != null && !vm.accounts.isNullOrEmpty()) { pending = null; handle(i) } }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); pending = intent }

    private fun handle(i: Intent) {
        when (i.action) {
            "open" -> vm.openMessage(i.getLongExtra("message", 0))
            Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> i.data?.takeIf { it.scheme.equals("mailto", true) }?.let { mailto(vm, it) }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val files = if (i.action == Intent.ACTION_SEND) listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
                else IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                vm.newMail(i.getStringArrayExtra(Intent.EXTRA_EMAIL)?.joinToString(", ") ?: "", i.getStringExtra(Intent.EXTRA_SUBJECT) ?: "", i.getStringExtra(Intent.EXTRA_TEXT) ?: "", files = files)
            }
        }
    }
}

private sealed interface Screen { data object Settings : Screen; data class Edit(val a: Account?) : Screen; data class Info(val what: About) : Screen }

@Composable private fun Main(vm: MainViewModel) {
    val accounts = vm.accounts
    var screen by remember { mutableStateOf<Screen?>(null) }
    val settingsScroll = remember(screen == null) { androidx.compose.foundation.ScrollState(0) } // gardé en revenant d'une sous-page
    val snack = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    LaunchedEffect(vm.notice) {
        val n = vm.notice ?: return@LaunchedEffect
        val r = kotlinx.coroutines.withTimeoutOrNull(if (n.undo != null) 5500 else 4000) { snack.showSnackbar(n.text, if (n.undo != null) "Annuler" else null, duration = SnackbarDuration.Indefinite) }
        if (r == SnackbarResult.ActionPerformed) n.undo?.invoke()
        if (vm.notice === n) vm.notice = null
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(accounts?.isNotEmpty()) {
        if (accounts?.isNotEmpty() == true && Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            accounts == null -> {}
            accounts.isEmpty() -> AccountScreen(vm, null, null)
            else -> Mailbox(vm) { screen = Screen.Settings }
        }
        if (accounts?.isNotEmpty() == true) {
            when (val s = screen) {
                Screen.Settings -> { BackHandler { screen = null }; SettingsScreen(vm, settingsScroll, { screen = null }, { screen = Screen.Info(it) }) { screen = Screen.Edit(it) } }
                is Screen.Info -> AboutScreen(s.what) { screen = Screen.Settings }
                is Screen.Edit -> { BackHandler { screen = Screen.Settings }; key(s) { AccountScreen(vm, s.a) { screen = Screen.Settings } } }
                null -> {}
            }
            vm.compose?.let { c ->
                // Le choix reste le même jusqu'à l'envoi, même si la fenêtre change de taille
                val phone = isPhone()
                if (remember(c.key) { phone }) PhoneComposer(vm, c) else Composer(vm, c)
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = if (isPhone() && screen == null && vm.compose == null) 62.dp else 0.dp).widthIn(max = 560.dp))
    }
}

@Composable private fun Mailbox(vm: MainViewModel, settings: () -> Unit) {
    var delete by remember { mutableStateOf<List<Conversation>?>(null) }
    var move by remember { mutableStateOf<List<Conversation>?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed); val scope = rememberCoroutineScope()

    if (isPhone()) Phone(vm, settings, { delete = it }, { move = it })
    else BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val total = maxWidth; val density = LocalDensity.current
        val three = total >= 960.dp; val two = total >= 600.dp
        // Le panneau de lecture garde toujours au moins 400 dp
        val side = if (three) vm.prefs.folderWidth.dp.coerceIn(200.dp, minOf(420.dp, total - 280.dp - 400.dp)) else 0.dp
        val list = vm.prefs.listWidth.dp.coerceIn(280.dp, maxOf(280.dp, total - side - (if (three) 400.dp else 300.dp)))
        @Composable fun handle(save: (Int) -> Unit, now: Int, max: Int, min: Int) {
            var w by remember { mutableFloatStateOf(0f) }
            Box(Modifier.width(9.dp).fillMaxHeight().background(MaterialTheme.colorScheme.background).pointerHoverIcon(PointerIcon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW)).draggable(
                rememberDraggableState { d -> w += with(density) { d.toDp().value }; save(w.toInt().coerceIn(min, max)) }, Orientation.Horizontal, startDragImmediately = true, onDragStarted = { w = now.toFloat() }), contentAlignment = Alignment.Center) {
                Box(Modifier.size(4.dp, 40.dp).background(MaterialTheme.colorScheme.outlineVariant, androidx.compose.foundation.shape.CircleShape))
            }
        }
        @Composable fun fab(m: Modifier) = ExtendedFloatingActionButton({ Text("Nouvel email") }, { Icon(Icons.Outlined.Edit, "Nouvel email") }, { vm.newMail() }, m.padding(20.dp), containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)

        if (three) Row(Modifier.fillMaxSize()) {
            Sidebar(vm, Modifier.width(side).fillMaxHeight(), {}, settings)
            handle({ vm.prefs.folderWidth = it }, side.value.toInt(), minOf(420, (total - list - 418.dp).value.toInt()).coerceAtLeast(200), 200)
            ConversationList(vm, Modifier.width(list).fillMaxHeight(), null, { delete = it }, { move = it })
            handle({ vm.prefs.listWidth = it }, list.value.toInt(), (total - side - 418.dp).value.toInt().coerceAtLeast(280), 280)
            Box(Modifier.weight(1f)) { Reader(vm, Modifier.fillMaxSize(), null, { delete = it }, { move = it }); fab(Modifier.align(Alignment.BottomEnd)) }
            BackHandler(vm.openKey != null || vm.selection.isNotEmpty()) { if (vm.selection.isNotEmpty()) vm.selection.clear() else vm.close() }
        } else ModalNavigationDrawer({
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.background, modifier = Modifier.width(300.dp)) { Sidebar(vm, Modifier.fillMaxSize(), { scope.launch { drawer.close() } }, { scope.launch { drawer.close() }; settings() }) }
        }, drawerState = drawer, gesturesEnabled = drawer.isOpen) {
            val menu: () -> Unit = { scope.launch { drawer.open() } }
            BackHandler(drawer.isOpen || vm.openKey != null || vm.selection.isNotEmpty()) { if (drawer.isOpen) scope.launch { drawer.close() } else if (vm.selection.isNotEmpty()) vm.selection.clear() else vm.close() }
            Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                if (two) {
                    ConversationList(vm, Modifier.width(list).fillMaxHeight(), menu, { delete = it }, { move = it })
                    handle({ vm.prefs.listWidth = it }, list.value.toInt(), (total - 309.dp).value.toInt(), 280)
                    Box(Modifier.weight(1f)) { Reader(vm, Modifier.fillMaxSize(), null, { delete = it }, { move = it }); fab(Modifier.align(Alignment.BottomEnd)) }
                } else if (vm.openKey != null) Reader(vm, Modifier.fillMaxSize(), { vm.close() }, { delete = it }, { move = it })
                else Box { ConversationList(vm, Modifier.fillMaxSize(), menu, { delete = it }, { move = it }); fab(Modifier.align(Alignment.BottomEnd)) }
            }
        }
    }

    delete?.let { l -> AlertDialog({ delete = null }, { TextButton({ vm.deleteForever(l); delete = null }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ delete = null }) { Text("Annuler") } },
        title = { Text("Supprimer définitivement ?") }, text = { Text((if (l.size == 1) "Cette conversation sera effacée" else "${l.size} conversations seront effacées") + " du serveur. On ne peut pas l'annuler.") }) }
    move?.let { l ->
        val acc = l.firstOrNull()?.acc
        AlertDialog({ move = null }, { TextButton({ move = null }) { Text("Annuler") } }, title = { Text("Déplacer vers…") }, text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(vm.folders.filter { f -> f.acc == acc && f.selectable && f.role !in setOf(Role.STARRED, Role.IMPORTANT, Role.DRAFTS, Role.SENT) && l.any { c -> c.msgs.any { it.folder != f.id } } }) { f ->
                    Row(Modifier.fillMaxWidth().clickable { vm.move(l, "déplacée") { f }; move = null }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(f.role.icon(), null, tint = parseColor(vm.prefs.colors[f.colorKey])); Text(if (f.role == Role.NONE) f.path else f.title, Modifier.padding(start = 12.dp))
                    }
                }
            }
        })
    }
}
