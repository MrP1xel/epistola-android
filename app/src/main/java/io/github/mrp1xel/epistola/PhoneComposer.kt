// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.mail.internet.InternetAddress

private enum class Extra { FORMAT, MORE }

/** Rédaction en plein écran, avec les outils au-dessus du clavier. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun PhoneComposer(vm: MainViewModel, c: Compose) = key(c.key) {
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var initial by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(c.cc.isNotBlank() || c.bcc.isNotBlank()) }
    var quote by remember { mutableStateOf(c.quote) }
    var extra by remember { mutableStateOf<Extra?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    var closing by remember { mutableStateOf(false) }
    fun state() = listOf(c.to, c.cc, c.bcc, c.subject, c.attachments.size)
    val start = remember { state() }
    fun attach(l: List<android.net.Uri>) { scope.launch { c.attachments = c.attachments + l.mapNotNull { vm.copyIn(it) } } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { attach(it) }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { attach(it) }

    fun html(use: (String) -> Unit) { web?.evaluateJavascript("document.body.innerHTML") { r -> try { use(JSONArray("[$r]").getString(0)) } catch (_: Exception) { c.error = "Le texte n'a pas pu être lu. Réessayez." } } }
    fun full(use: (String) -> Unit) = html { use(it + (quote?.html ?: "")) }
    fun cmd(name: String, arg: String? = null) { web?.evaluateJavascript("document.execCommand('$name',false,${arg?.let { JSONObject.quote(it) } ?: "null"})", null); web?.requestFocus() }
    fun close() { if (!c.busy) html { if (it == (initial ?: it) && start == state()) vm.compose = null else closing = true } }

    BackHandler { if (extra != null) extra = null else close() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val soft = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground)
                FilledIconButton({ close() }, Modifier.size(44.dp), colors = soft) { Icon(Icons.Outlined.Close, "Fermer") }
                Text(when (c.mode) { Mode.NEW -> "Nouveau message"; Mode.FORWARD -> "Transfert"; Mode.DRAFT -> "Brouillon"; else -> "Réponse" }, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                FilledIconButton({ files.launch(arrayOf("*/*")) }, Modifier.size(44.dp), colors = soft) { Icon(Icons.Outlined.AttachFile, "Joindre un fichier") }
                Button({ full { vm.send(c, it) } }, Modifier.height(44.dp), enabled = !c.busy && (c.to + c.cc + c.bcc).isNotBlank(), contentPadding = PaddingValues(horizontal = 16.dp),
                    colors = ButtonDefaults.buttonColors(disabledContainerColor = MaterialTheme.colorScheme.primaryContainer, disabledContentColor = MaterialTheme.colorScheme.primary.copy(alpha = .7f))) {
                    Text("Envoyer ", fontWeight = FontWeight.Bold)
                    if (c.busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(16.dp))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            c.error?.let { Text(it, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.error).padding(12.dp), color = MaterialTheme.colorScheme.onError) }
            // Beaucoup de destinataires ne doivent pas repousser le texte hors de l'écran
            Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                val accounts = vm.accounts.orEmpty()
                var open by remember { mutableStateOf(false) }
                Line("De", Modifier.clickable(accounts.size > 1) { open = true }) {
                    Text(accounts.firstOrNull { it.id == c.account }?.email ?: "", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (accounts.size > 1) Icon(Icons.Outlined.ArrowDropDown, "Changer de compte")
                    DropdownMenu(open, { open = false }) { for (a in accounts) DropdownMenuItem({ Text(a.email) }, { c.account = a.id; open = false }) }
                }
                Recipients(vm, "À", c.to, c.to.isBlank(), { c.to = it }) { if (!more) Text("Cc / Cci", Modifier.clip(CircleShape).clickable { more = true }.padding(8.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge) }
                if (more) { Recipients(vm, "Cc", c.cc, false, { c.cc = it }); Recipients(vm, "Cci", c.bcc, false, { c.bcc = it }) }
                Line("Objet") {
                    BasicTextField(c.subject, { c.subject = it }, Modifier.weight(1f), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { inner -> Box { if (c.subject.isEmpty()) Text("Objet du message", color = MaterialTheme.colorScheme.onSurfaceVariant); inner() } })
                }
            }
            Editor(c, c.html, true, Modifier.weight(1f).fillMaxWidth(), { web = it }) { if (initial == null) initial = it }

            if (c.attachments.isNotEmpty()) Column(Modifier.heightIn(max = 130.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), Arrangement.spacedBy(6.dp)) {
                for (a in c.attachments) Row(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Description, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(a.name, Modifier.weight(1f).padding(horizontal = 10.dp), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text("${maxOf(1, a.file.length() / 1024)} Ko", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    IconButton({ c.attachments = c.attachments - a }, Modifier.size(44.dp)) { Icon(Icons.Outlined.Close, "Retirer ${a.name}", Modifier.size(18.dp)) }
                }
            }
            quote?.let { q ->
                val bar = MaterialTheme.colorScheme.primary
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp)).background(MaterialTheme.colorScheme.background)
                    .drawBehind { drawRect(bar, size = Size(3.dp.toPx(), size.height)) }.padding(start = 14.dp, end = 12.dp, top = 8.dp)) {
                    val typing = WindowInsets.isImeVisible
                    Text(q.head, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = if (typing) 1 else 2, overflow = TextOverflow.Ellipsis)
                    if (!typing && q.excerpt.isNotBlank()) Text("« ${q.excerpt} »", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row {
                        @Composable fun l(t: String, f: () -> Unit) = Text(t, Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = f).padding(end = 14.dp, top = 8.dp, bottom = 10.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        l("Afficher le texte cité") { web?.evaluateJavascript("document.body.insertAdjacentHTML('beforeend',${JSONObject.quote(q.html)})") { quote = null } }
                        l("Retirer") { quote = null }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (extra != null) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                @Composable fun b(i: ImageVector, d: String, f: () -> Unit) = IconButton(f, Modifier.size(48.dp)) { Icon(i, d, Modifier.size(22.dp)) }
                if (extra == Extra.FORMAT) {
                    b(Icons.Outlined.FormatBold, "Gras") { cmd("bold") }; b(Icons.Outlined.FormatItalic, "Italique") { cmd("italic") }; b(Icons.Outlined.FormatUnderlined, "Souligné") { cmd("underline") }
                    b(Icons.Outlined.FormatStrikethrough, "Barré") { cmd("strikeThrough") }; b(Icons.Outlined.FormatColorText, "Rouge") { cmd("foreColor", "#c01c28") }
                } else {
                    b(Icons.Outlined.FormatListNumbered, "Liste numérotée") { cmd("insertOrderedList") }; b(Icons.Outlined.FormatClear, "Effacer la mise en forme") { cmd("removeFormat"); cmd("unlink") }
                    TextButton({ if (!c.busy) full { vm.saveDraft(c, it) } }) { Icon(Icons.Outlined.Save, null, Modifier.size(20.dp)); Text(" Enregistrer le brouillon") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                @Composable fun b(i: ImageVector, d: String, on: Boolean = false, f: () -> Unit) = Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClick = f).padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val t = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    Icon(i, null, Modifier.size(22.dp), tint = t); Text(d, style = MaterialTheme.typography.labelSmall, color = t, maxLines = 1)
                }
                b(Icons.Outlined.AttachFile, "Joindre") { files.launch(arrayOf("*/*")) }
                b(Icons.Outlined.Image, "Photo") { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                b(Icons.Outlined.FormatBold, "Format", extra == Extra.FORMAT) { extra = if (extra == Extra.FORMAT) null else Extra.FORMAT }
                b(Icons.AutoMirrored.Outlined.FormatListBulleted, "Liste") { cmd("insertUnorderedList") }
                b(Icons.Outlined.Link, "Lien") { link = "https://" }
                b(Icons.Outlined.MoreVert, "Plus", extra == Extra.MORE) { extra = if (extra == Extra.MORE) null else Extra.MORE }
            }
        }
    }
    link?.let { l -> AlertDialog({ link = null }, { TextButton({ cmd("createLink", l); link = null }, enabled = l.length > 8) { Text("Ajouter") } }, dismissButton = { TextButton({ link = null }) { Text("Annuler") } },
        title = { Text("Lien sur le texte sélectionné") }, text = { OutlinedTextField(l, { link = it }, singleLine = true) }) }
    if (closing) AlertDialog({ closing = false }, { TextButton({ closing = false; full { vm.saveDraft(c, it) } }) { Text("Enregistrer le brouillon") } },
        dismissButton = { TextButton({ closing = false; vm.compose = null }) { Text("Abandonner", color = MaterialTheme.colorScheme.error) } }, title = { Text("Garder ce message ?") }, text = { Text("Le brouillon sera rangé dans le dossier Brouillons du compte.") })
}

@Composable private fun Line(label: String, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Column {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(56.dp), color = MaterialTheme.colorScheme.onSurfaceVariant); content()
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

private fun parse(s: String): List<InternetAddress>? = try { Mime.parseAddresses(s).toList() } catch (_: Exception) { null }

/** Une pastille par destinataire ; ce qui est en cours de frappe compte aussi, même sans validation. */
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Recipients(vm: MainViewModel, label: String, value: String, focus: Boolean, change: (String) -> Unit, end: @Composable () -> Unit = {}) {
    val first = remember { if (value.isBlank()) emptyList() else parse(value) }
    var chips by remember { mutableStateOf(first.orEmpty()) }
    var text by remember { mutableStateOf(if (first == null) value else "") }
    var found by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val focuser = remember { FocusRequester() }
    fun set(l: List<InternetAddress>, t: String) { chips = l; text = t; change(listOf(Mime.addresses(l.toTypedArray()), t.trim()).filter { it.isNotBlank() }.joinToString(", ")) }
    /** Transforme le texte en pastilles s'il ne contient que des adresses correctes. */
    fun commit(t: String): Boolean { val l = t.trim().trim(',', ';').trim().takeIf { it.isNotEmpty() }?.let(::parse) ?: return false; set(chips + l, ""); return true }
    LaunchedEffect(Unit) { if (focus) { delay(150); try { focuser.requestFocus() } catch (_: IllegalStateException) {} } }
    LaunchedEffect(text) { delay(150); val t = text.trim(); found = if (t.length >= 2) withContext(Dispatchers.IO) { vm.db.contacts(t) } else emptyList() }

    Line(label) {
        FlowRow(Modifier.weight(1f).padding(vertical = 6.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(4.dp)) {
            for (a in chips) Row(Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer).clickable { set(chips - a, text) }.padding(start = 4.dp, end = 10.dp).height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                val n = a.personal?.ifBlank { null } ?: a.address
                Avatar(n, a.address, 28.dp)
                Text(n, Modifier.padding(horizontal = 8.dp).widthIn(max = 180.dp), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.Close, "Retirer $n", Modifier.size(16.dp))
            }
            BasicTextField(text, { t -> if (!(t.length > text.length && t.last() in ",; " && '@' in t && commit(t))) set(chips, t) }, Modifier.weight(1f).widthIn(min = 100.dp).heightIn(min = 36.dp).wrapContentHeight().focusRequester(focuser), singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { if (!commit(text)) defaultKeyboardAction(ImeAction.Next) }))
        }
        end()
    }
    if (found.isNotEmpty()) Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.background).padding(4.dp)) {
        for ((addr, name) in found.take(4)) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { set(chips + InternetAddress(addr, name.ifBlank { null }, "UTF-8"), "") }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(name.ifBlank { addr }, addr, 36.dp)
            Column(Modifier.padding(start = 10.dp)) {
                Text(name.ifBlank { addr }, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (name.isNotBlank()) Text(addr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
