// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.annotation.SuppressLint
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Le corps du message. L'email cité ne peut rien exécuter : aucune source de script n'est permise, seules nos commandes passent. */
@SuppressLint("SetJavaScriptEnabled")
@Composable fun Editor(c: Compose, html: String, phone: Boolean, modifier: Modifier, web: (WebView?) -> Unit, ready: (String) -> Unit) = AndroidView({ ctx ->
    WebView(ctx).apply {
        settings.apply { javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false; blockNetworkLoads = true }
        // Le texte d'invite n'est pas dans le corps : il ne part jamais avec le message
        val hint = phone && html.startsWith("<br>")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true
            override fun onPageFinished(v: WebView, u: String?) {
                if (hint) v.evaluateJavascript("document.body.addEventListener('input',function(){document.body.removeAttribute('data-hint')},{once:true})", null)
                v.evaluateJavascript("document.body.contentEditable=true;document.execCommand('styleWithCSS',false,true);document.body.innerHTML") { r -> try { ready(JSONArray("[$r]").getString(0)) } catch (_: Exception) {} }
                if (c.mode == Mode.REPLY || c.mode == Mode.REPLY_ALL) { v.requestFocus(); v.evaluateJavascript("document.body.focus()", null) }
            }
        }
        loadDataWithBaseURL(null, "<!DOCTYPE html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width'><meta http-equiv=Content-Security-Policy content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\">" +
            "<style>body{margin:0;padding:14px;min-height:${if (phone) "60" else "90"}vh;font:16px/1.5 sans-serif;color:#1d1d1f;outline:0;overflow-wrap:break-word}img{max-width:100%}" +
            "body[data-hint]::before{content:attr(data-hint);position:absolute;color:#888;pointer-events:none}</style></head><body${if (hint) " data-hint=\"Écris ton message…\"" else ""}>$html</body></html>", "text/html", "utf-8", null)
        web(this)
    }
}, modifier, onRelease = { web(null); it.destroy() })

/** Nouvel email, dans une fenêtre centrée au-dessus de la boîte. */
@SuppressLint("SetJavaScriptEnabled")
@Composable fun Composer(vm: MainViewModel, c: Compose) = key(c.key) {
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var more by remember { mutableStateOf(c.cc.isNotBlank() || c.bcc.isNotBlank()) }
    var closing by remember { mutableStateOf(false) }
    var initial by remember { mutableStateOf<String?>(null) }
    val start = remember { listOf(c.to, c.cc, c.bcc, c.subject, c.attachments.size) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> scope.launch { c.attachments = c.attachments + l.mapNotNull { vm.copyIn(it) } } }

    fun html(use: (String) -> Unit) { web?.evaluateJavascript("document.body.innerHTML") { r -> use(try { JSONArray("[$r]").getString(0) } catch (e: Exception) { "" }) } }
    fun cmd(name: String, arg: String? = null) { web?.evaluateJavascript("document.execCommand('$name',false,${arg?.let { org.json.JSONObject.quote(it) } ?: "null"})", null); web?.requestFocus() }
    fun close() { if (!c.busy) html { h -> if (h == (initial ?: h) && start == listOf(c.to, c.cc, c.bcc, c.subject, c.attachments.size)) vm.compose = null else closing = true } }

    BackHandler { close() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f)).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { close() }, contentAlignment = Alignment.Center) {
        Surface(Modifier.safeDrawingPadding().padding(8.dp).widthIn(max = 860.dp).fillMaxWidth().fillMaxHeight(.94f).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {},
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
            Column {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ close() }) { Icon(Icons.Outlined.Close, "Fermer") }
                    Text(when (c.mode) { Mode.NEW -> "Nouvel email"; Mode.FORWARD -> "Transférer"; Mode.DRAFT -> "Brouillon"; else -> "Répondre" }, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    IconButton({ pick.launch(arrayOf("*/*")) }) { Icon(Icons.Outlined.AttachFile, "Joindre un fichier") }
                    Button({ html { vm.send(c, it) } }, enabled = !c.busy) {
                        if (c.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(18.dp)); Text("  Envoyer")
                    }
                }
                c.error?.let { Text(it, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.error).padding(12.dp), color = MaterialTheme.colorScheme.onError) }
                val accounts = vm.accounts.orEmpty()
                if (accounts.size > 1) {
                    var open by remember { mutableStateOf(false) }
                    Field("De") { Box {
                        Row(Modifier.clickable { open = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text(accounts.firstOrNull { it.id == c.account }?.email ?: ""); Icon(Icons.Outlined.ArrowDropDown, "Changer de compte") }
                        DropdownMenu(open, { open = false }) { accounts.forEach { a -> DropdownMenuItem({ Text("${a.name} — ${a.email}") }, { c.account = a.id; open = false }) } }
                    } }
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { AddressField(vm, "À", c.to, focus = c.to.isBlank()) { c.to = it } }; if (!more) TextButton({ more = true }) { Text("Cc/Cci") } }
                if (more) { AddressField(vm, "Cc", c.cc) { c.cc = it }; AddressField(vm, "Cci", c.bcc) { c.bcc = it } }
                Field("Objet") { BasicTextField(c.subject, { c.subject = it }, Modifier.fillMaxWidth().padding(vertical = 4.dp), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)) }
                if (c.attachments.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                    c.attachments.forEach { a -> InputChip(false, { c.attachments = c.attachments - a }, { Text("${a.name} (${maxOf(1, a.file.length() / 1024)} Ko)") }, trailingIcon = { Icon(Icons.Outlined.Close, "Retirer", Modifier.size(16.dp)) }) }
                }
                var link by remember { mutableStateOf<String?>(null) }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                    @Composable fun b(i: ImageVector, d: String, f: () -> Unit) = IconButton(f, Modifier.size(42.dp)) { Icon(i, d, Modifier.size(20.dp)) }
                    b(Icons.Outlined.FormatBold, "Gras") { cmd("bold") }; b(Icons.Outlined.FormatItalic, "Italique") { cmd("italic") }; b(Icons.Outlined.FormatUnderlined, "Souligné") { cmd("underline") }; b(Icons.Outlined.FormatStrikethrough, "Barré") { cmd("strikeThrough") }
                    b(Icons.AutoMirrored.Outlined.FormatListBulleted, "Liste à puces") { cmd("insertUnorderedList") }; b(Icons.Outlined.FormatListNumbered, "Liste numérotée") { cmd("insertOrderedList") }
                    b(Icons.Outlined.FormatColorText, "Rouge") { cmd("foreColor", "#c01c28") }; b(Icons.Outlined.Link, "Lien") { link = "https://" }; b(Icons.Outlined.FormatClear, "Effacer la mise en forme") { cmd("removeFormat"); cmd("unlink") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                link?.let { l -> AlertDialog({ link = null }, { TextButton({ cmd("createLink", link); link = null }, enabled = l.length > 8) { Text("Ajouter") } }, dismissButton = { TextButton({ link = null }) { Text("Annuler") } },
                    title = { Text("Lien sur le texte sélectionné") }, text = { OutlinedTextField(l, { link = it }, singleLine = true) }) }
                Editor(c, c.html + (c.quote?.html ?: ""), false, Modifier.weight(1f).fillMaxWidth(), { web = it }) { if (initial == null) initial = it }
            }
        }
    }
    if (closing) AlertDialog({ closing = false }, { TextButton({ closing = false; html { vm.saveDraft(c, it) } }) { Text("Enregistrer le brouillon") } },
        dismissButton = { TextButton({ closing = false; vm.compose = null }) { Text("Abandonner", color = MaterialTheme.colorScheme.error) } }, title = { Text("Garder ce message ?") }, text = { Text("Le brouillon sera rangé dans le dossier Brouillons du compte.") })
}

@Composable private fun Field(label: String, content: @Composable () -> Unit) = Column {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(56.dp), color = MaterialTheme.colorScheme.onSurfaceVariant); Box(Modifier.weight(1f)) { content() }
    }
    HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable private fun AddressField(vm: MainViewModel, label: String, value: String, focus: Boolean = false, change: (String) -> Unit) {
    var tf by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    var found by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val focuser = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { if (focus) { delay(150); try { focuser.requestFocus() } catch (_: IllegalStateException) {} } }
    val typed = tf.text.substringAfterLast(',').trim()
    var edited by remember { mutableStateOf(false) }
    LaunchedEffect(typed) { delay(150); found = if (edited && typed.length >= 2) withContext(Dispatchers.IO) { vm.db.contacts(typed) } else emptyList() }
    Field(label) { Box {
        BasicTextField(tf, { edited = edited || it.text != tf.text; tf = it; change(it.text) }, Modifier.fillMaxWidth().focusRequester(focuser).padding(vertical = 4.dp), singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email, imeAction = androidx.compose.ui.text.input.ImeAction.Next))
        DropdownMenu(found.isNotEmpty(), { found = emptyList() }, properties = PopupProperties(focusable = false)) {
            found.forEach { (addr, name) -> DropdownMenuItem({ Column { Text(name.ifBlank { addr }); if (name.isNotBlank()) Text(addr, style = MaterialTheme.typography.bodySmall) } }, {
                val head = tf.text.substringBeforeLast(',', "").let { if (it.isBlank()) "" else "$it, " }
                val full = head + (if (name.isBlank()) addr else Mime.addresses(arrayOf(javax.mail.internet.InternetAddress(addr, name, "UTF-8")))) + ", "
                tf = TextFieldValue(full, TextRange(full.length)); change(full); edited = false; found = emptyList()
            }) }
        }
    } }
}
