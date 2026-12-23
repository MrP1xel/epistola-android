// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.webkit.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

fun openLink(ctx: Context, vm: MainViewModel, uri: String) {
    val u = Uri.parse(uri)
    if (u.scheme.equals("mailto", true)) { mailto(vm, u); return }
    if (u.scheme?.lowercase() !in setOf("http", "https", "tel")) return
    try { ctx.startActivity(Intent(if (u.scheme.equals("tel", true)) Intent.ACTION_DIAL else Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (e: Exception) { vm.notice = Notice("Aucune application pour ouvrir ce lien") }
}

fun mailto(vm: MainViewModel, u: Uri) {
    val s = u.schemeSpecificPart ?: ""
    val q = Uri.parse("x://x/?" + (u.encodedSchemeSpecificPart ?: "").substringAfter('?', ""))
    fun p(n: String) = q.queryParameterNames.firstOrNull { it.equals(n, true) }?.let { q.getQueryParameter(it) } ?: ""
    vm.newMail(s.substringBefore('?'), p("subject"), p("body"), p("cc"))
}

@Composable fun Reader(vm: MainViewModel, modifier: Modifier, back: (() -> Unit)?, askDelete: (List<Conversation>) -> Unit, askMove: (List<Conversation>) -> Unit) {
    Column(modifier.background(MaterialTheme.colorScheme.background)) {
        val c = vm.conversations.firstOrNull { it.key == vm.openKey }
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Retour") }
            Text(if (vm.thread.isEmpty()) "" else vm.thread.first().subject.ifBlank { "(sans objet)" }, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c != null && vm.selection.isEmpty()) Actions(vm, listOf(c), askDelete, askMove)
        }
        if (vm.openKey == null) Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.MailOutline, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.outlineVariant)
            Text("Aucune conversation ouverte", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        else Messages(vm, Modifier.fillMaxSize())
    }
}

/** Pastille ronde avec les initiales, ou le logo quand on l'a. */
@Composable fun Avatar(name: String, address: String, size: androidx.compose.ui.unit.Dp, logo: android.graphics.Bitmap? = null) =
    Box(Modifier.size(size).clip(CircleShape).background(ACCOUNT_COLORS[Math.floorMod(address.hashCode(), ACCOUNT_COLORS.size)]), contentAlignment = Alignment.Center) {
        if (logo != null) Image(logo.asImageBitmap(), "Logo de l'expéditeur", Modifier.fillMaxSize())
        else Text(name.split(" ").filter { it.firstOrNull()?.isLetterOrDigit() == true }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }, color = Color.White, fontWeight = FontWeight.Bold,
            style = if (size < 36.dp) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium)
    }

/** Les messages d'une conversation : les non lus et le dernier sont dépliés. */
@Composable fun Messages(vm: MainViewModel, modifier: Modifier, phone: Boolean = false, header: @Composable () -> Unit = {}) = key(vm.openKey) {
    val expanded = remember { mutableStateMapOf<Long, Boolean>() }
    val start = remember(vm.thread.isEmpty()) { vm.thread.filter { it.unread }.map { it.id }.toSet() + setOfNotNull(vm.focus?.takeIf { f -> vm.thread.any { it.id == f } } ?: vm.thread.lastOrNull()?.id) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = if (phone) 16.dp else 96.dp), Arrangement.spacedBy(10.dp)) {
        header()
        for (m in vm.thread) key(m.id) { MessageCard(vm, m, expanded[m.id] ?: (m.id in start), phone) { expanded[m.id] = !(expanded[m.id] ?: (m.id in start)) } }
    }
}

@Composable private fun MessageCard(vm: MainViewModel, m: Msg, open: Boolean, phone: Boolean, toggle: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var mail by remember { mutableStateOf<ParsedMail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var images by remember { mutableStateOf(vm.prefs.remoteImages) }
    var logo by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var showUnsub by remember { mutableStateOf(true) }
    LaunchedEffect(open, attempt) {
        if (open && mail == null) { error = null; try { mail = vm.engine.body(m) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = explain(e) } }
    }
    LaunchedEffect(mail) { mail?.let { logo = vm.logo(m, it) } }

    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))) {
        Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(m.sender, m.from, 42.dp, logo)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(m.sender, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (open) m.from + (if (m.to.isNotBlank()) "  →  ${m.to}" else "") + (if (m.cc.isNotBlank()) "  Cc : ${m.cc}" else "") else m.preview.trim(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis)
            }
            if (m.attachments) Icon(Icons.Outlined.AttachFile, "Pièce jointe", Modifier.size(18.dp))
            Text(shortDate(m.date), Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (phone && !open) Icon(Icons.Outlined.ChevronRight, "Déplier", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            else IconButton({ vm.starMessage(m) }) { if (m.star) Icon(Icons.Filled.Star, "Retirer l'étoile", tint = STAR) else Icon(Icons.Outlined.StarOutline, "Suivre") }
            if (open) {
                if (m.role == Role.DRAFTS) IconButton({ vm.reply(m, Mode.DRAFT) }) { Icon(Icons.Outlined.Edit, "Modifier le brouillon") }
                else if (!phone) IconButton({ vm.reply(m, Mode.REPLY) }) { Icon(Icons.AutoMirrored.Outlined.Reply, "Répondre") }
            }
        }
        if (!open) return@Column
        val p = mail
        if (error != null) { Banner(Icons.Outlined.CloudOff, error!!, "Réessayer", { attempt++ }); return@Column }
        if (p == null) { LinearProgressIndicator(Modifier.fillMaxWidth().padding(12.dp)); return@Column }
        addressKey(m.from)?.takeIf { m.role == Role.JUNK && it !in vm.prefs.accepted }?.let { a -> Banner(Icons.Outlined.Report, "Cet email est dans Spam. Si vous connaissez l'expéditeur :", "Toujours accepter", { vm.accept(a, true, setOf(m.id)) }) }
        val unsub = p.unsubscribe
        if (unsub != null && showUnsub) Banner(Icons.Outlined.Unsubscribe, "Cet email vient d'une liste de diffusion.", "Se désabonner", { openLink(ctx, vm, unsub) }) { showUnsub = false }
        if (p.hasRemoteImages && !images) Banner(Icons.Outlined.ImageNotSupported, "Les images distantes ne sont pas affichées.", "Afficher", { images = true })
        Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.White)) { MailBody(vm, p, images) }
        if (vm.prefs.embedMedia) for (l in remember(p) { MediaLinks.find((p.html ?: "") + "\n" + p.text) }) key(l.embed) { Media(vm, l) }
        for (a in p.attachments) Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f)).clickable {
            scope.launch {
                try {
                    val f = withContext(Dispatchers.IO) { Mime.extract(vm.db.rawFile(m.id), a.index, File(ctx.cacheDir, "attachments/${m.id}")) }
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                    val type = if (a.type == "application/octet-stream") MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: a.type else a.type
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val share = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    share.clipData = android.content.ClipData.newRawUri("", uri)
                    try { ctx.startActivity(view) } catch (e: android.content.ActivityNotFoundException) { ctx.startActivity(Intent.createChooser(share, a.name)) }
                } catch (e: Exception) { vm.notice = Notice("Pièce jointe : ${explain(e)}") }
            }
        }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AttachFile, null, Modifier.size(20.dp)); Text(a.name, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            SaveButton(vm, m, a)
        }
        HeaderDetails(m, p)
        if (m.role != Role.DRAFTS && !phone) Row(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) {
            TextButton({ vm.reply(m, Mode.REPLY) }) { Icon(Icons.AutoMirrored.Outlined.Reply, null, Modifier.size(18.dp)); Text(" Répondre") }
            if ((m.to + "," + m.cc).count { it == '@' } > 1) TextButton({ vm.reply(m, Mode.REPLY_ALL) }) { Icon(Icons.AutoMirrored.Outlined.ReplyAll, null, Modifier.size(18.dp)); Text(" Répondre à tous") }
            TextButton({ vm.reply(m, Mode.FORWARD) }) { Icon(Icons.AutoMirrored.Outlined.Forward, null, Modifier.size(18.dp)); Text(" Transférer") }
        }
    }
}

@Composable private fun SaveButton(vm: MainViewModel, m: Msg, a: Attachment) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument(a.type)) { uri ->
        if (uri != null) scope.launch {
            vm.notice = try {
                withContext(Dispatchers.IO) { val f = Mime.extract(vm.db.rawFile(m.id), a.index, File(ctx.cacheDir, "attachments/${m.id}")); ctx.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } } }
                Notice("« ${a.name} » enregistré")
            } catch (e: Exception) { Notice("Enregistrement impossible : ${explain(e)}") }
        }
    }
    IconButton({ pick.launch(Mime.safeName(a.name)) }, Modifier.size(32.dp)) { Icon(Icons.Outlined.Download, "Enregistrer ${a.name}", Modifier.size(20.dp)) }
}

@Composable private fun Banner(icon: ImageVector, text: String, action: String, onClick: () -> Unit, close: (() -> Unit)? = null) {
    Row(Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = .16f)).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp)); Text(text, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick) { Text(action) }
        if (close != null) IconButton(close) { Icon(Icons.Outlined.Close, "Fermer", Modifier.size(18.dp)) }
    }
}

@Composable private fun HeaderDetails(m: Msg, p: ParsedMail) {
    var open by remember { mutableStateOf(false) }; var full by remember { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    @Composable fun expander(t: String, o: Boolean, f: () -> Unit) = Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = f).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (o) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null, Modifier.size(18.dp)); Text(t, style = MaterialTheme.typography.bodySmall)
    }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        expander("Détails de l'en-tête", open) { open = !open }
        if (!open) return@Column
        SelectionContainer { Column(Modifier.padding(start = 24.dp)) {
            for ((k, v) in listOf("Date" to DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.LONG, java.util.Locale.FRENCH).format(Date(m.date)), "Return-Path" to p.returnPath, "Message-ID" to p.messageId, "Logiciel" to p.mailer,
                "Authentification" to HeaderTools.authSummary(p.auth))) if (!v.isNullOrBlank()) Row {
                Text(k, Modifier.width(130.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(v, style = MaterialTheme.typography.bodySmall)
            }
        } }
        Row(Modifier.padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            expander("En-tête complet", full) { full = !full }
            if (full) TextButton({ clip.setText(AnnotatedString(p.rawHeaders)) }) { Text("Copier") }
        }
        if (full) SelectionContainer {
            Text(p.rawHeaders, Modifier.fillMaxWidth().heightIn(max = 300.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f), RoundedCornerShape(6.dp)).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp),
                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Le contenu d'un email : sans JavaScript, sans accès aux fichiers, et sans réseau tant que les images ne sont pas demandées. */
@SuppressLint("SetJavaScriptEnabled")
@Composable private fun MailBody(vm: MainViewModel, p: ParsedMail, images: Boolean) {
    val ctx = LocalContext.current
    val dir = ctx.filesDir
    val family = vm.prefs.fontFamily; val size = vm.prefs.fontSize
    val page = remember(p, images, family, size) {
        val font = if (family.isNotBlank() && Fonts.installed(dir, family))
            "@font-face{font-family:EpistolaFont;src:url(data:font/ttf;base64,${Base64.encodeToString(Fonts.file(dir, family, 400).readBytes(), Base64.NO_WRAP)})}" else ""
        val net = if (images) "img-src data: http: https:; media-src http: https:; font-src data: https:; style-src 'unsafe-inline' https:" else "img-src data:; font-src data:; style-src 'unsafe-inline'"
        "<!DOCTYPE html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width'><meta http-equiv=Content-Security-Policy content=\"default-src 'none'; $net\"><style>$font" +
            "html,body{margin:0;padding:0;background:#fff;color:#1d1d1f;height:auto!important}body{padding:12px;font:${if (size > 0) size + 1 else 15}px/1.5 EpistolaFont,sans-serif;overflow-wrap:break-word}" +
            "img{max-width:100%;height:auto}blockquote{margin:0 0 0 6px;padding-left:12px;border-left:3px solid #ccc;color:#555}summary{color:#777;font-size:13px;padding:4px 0}a{color:#1c71d8}</style></head><body>" +
            (p.html ?: Mime.plainToHtml(p.text)) + "</body></html>"
    }
    AndroidView({ c ->
        WebView(c).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            settings.apply { javaScriptEnabled = false; allowFileAccess = false; allowContentAccess = false; domStorageEnabled = false; setGeolocationEnabled(false); setSupportZoom(true); builtInZoomControls = true; displayZoomControls = false; textZoom = 100; cacheMode = WebSettings.LOAD_DEFAULT }
            isVerticalScrollBarEnabled = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { if (r.hasGesture()) openLink(c, vm, r.url.toString()); return true }
            }
        }
    }, Modifier.fillMaxWidth().heightIn(min = 40.dp), update = { w ->
        if (w.tag != page) { w.tag = page; w.settings.blockNetworkLoads = !images; w.settings.blockNetworkImage = !images; w.loadDataWithBaseURL(null, page, "text/html", "utf-8", null) }
    }, onRelease = { it.destroy() })
}

@SuppressLint("SetJavaScriptEnabled")
@Composable private fun Media(vm: MainViewModel, l: MediaLink) {
    val ctx = LocalContext.current
    var load by remember { mutableStateOf(vm.prefs.embedAutoload) }
    val video = l is MediaLink.Video
    Column(Modifier.padding(12.dp).widthIn(max = if (video) 640.dp else 2000.dp).fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (video) "Vidéo YouTube" else "Carte Google Maps", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            TextButton({ openLink(ctx, vm, l.url) }) { Text("Ouvrir dans le navigateur") }
        }
        if (!load) { OutlinedButton({ load = true }) { Text(if (video) "Afficher la vidéo" else "Afficher la carte") }; return@Column }
        AndroidView({ c ->
            WebView(c).apply {
                settings.apply { javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false; domStorageEnabled = !video; mediaPlaybackRequiresUserGesture = true; setSupportMultipleWindows(false) }
                setBackgroundColor(if (video) android.graphics.Color.BLACK else android.graphics.Color.LTGRAY)
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean { if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) android.util.Log.w("Epistola", "embed: ${m.message()}"); return true }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        if (!r.isForMainFrame || !r.hasGesture()) return false
                        openLink(c, vm, r.url.toString()); return true
                    }
                }
                if (video) loadUrl(l.embed, mapOf("Referer" to "https://localhost/"))
                else loadDataWithBaseURL("https://localhost/", "<body style='margin:0'><iframe src='${l.embed.replace("'", "%27").replace("&", "&amp;")}' style='border:0;width:100%;height:320px'></iframe>", "text/html", "utf-8", null)
            }
        }, Modifier.fillMaxWidth().then(if (video) Modifier.aspectRatio(16f / 9f) else Modifier.height(320.dp)).clip(RoundedCornerShape(8.dp)), onRelease = { it.destroy() })
    }
}
