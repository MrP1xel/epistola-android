// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.accounts.AccountManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable fun SettingsScreen(vm: MainViewModel, scroll: ScrollState, close: () -> Unit, about: (About) -> Unit, edit: (Account?) -> Unit) {
    val p = vm.prefs; val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    Page("Préférences", close, scroll) {
        Section("Comptes")
        vm.accounts.orEmpty().forEach { a ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { edit(a) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(accountColor(a), CircleShape)); Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Text(a.name, fontWeight = FontWeight.Bold); if (a.name != a.email) Text(a.email, style = MaterialTheme.typography.bodySmall) }
                Icon(Icons.Outlined.ChevronRight, "Modifier")
            }
        }
        OutlinedButton({ edit(null) }) { Icon(Icons.Outlined.Add, null); Text(" Ajouter un compte") }

        Section("Thème de couleurs")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf(null) + PALETTES).forEach { t ->
                val on = p.theme == (t?.id ?: "")
                Column(Modifier.clip(RoundedCornerShape(10.dp)).then(if (on) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = .15f)) else Modifier)
                    .clickable { p.theme = t?.id ?: "" }.padding(8.dp).width(112.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Preview(t ?: if (androidx.compose.foundation.isSystemInDarkTheme()) SYSTEM_DARK else SYSTEM_LIGHT)
                    Text(t?.name ?: "Appareil", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
            }
        }

        Section("Police d'écriture")
        var busy by remember { mutableStateOf<String?>(null) }; var message by remember { mutableStateOf<String?>(null) }; var other by remember { mutableStateOf("") }
        fun choose(f: String) { scope.launch {
            message = null
            if (f.isNotBlank() && !Fonts.installed(ctx.filesDir, f)) { busy = f; try { Fonts.download(ctx.filesDir, f) } catch (e: Exception) { message = e.message ?: explain(e); busy = null; return@launch }; busy = null }
            p.fontFamily = f
        } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf("") + (Fonts.SUGGESTED + p.fontFamily).filter { it.isNotBlank() }.distinct()).forEach { f ->
                FilterChip(p.fontFamily == f, { choose(f) }, { Text(f.ifBlank { "Police de l'appareil" }) }, enabled = busy == null, trailingIcon = when {
                    busy == f && f.isNotBlank() -> { { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) } }
                    f.isNotBlank() && !Fonts.installed(ctx.filesDir, f) -> { { Icon(Icons.Outlined.Download, "À télécharger", Modifier.size(16.dp)) } }
                    else -> null
                })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(other, { other = it }, Modifier.weight(1f), label = { Text("Autre police de Google Fonts") }, singleLine = true); TextButton({ choose(other.trim()) }, enabled = other.isNotBlank() && busy == null) { Text("Télécharger") }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Taille : " + if (p.fontSize == 0) "celle de l'appareil" else "${p.fontSize}", Modifier.weight(1f))
            IconButton({ p.fontSize = ((if (p.fontSize == 0) 14 else p.fontSize) - 1).coerceAtLeast(10) }) { Icon(Icons.Outlined.Remove, "Plus petit") }
            IconButton({ p.fontSize = ((if (p.fontSize == 0) 14 else p.fontSize) + 1).coerceAtMost(22) }) { Icon(Icons.Outlined.Add, "Plus grand") }
            TextButton({ p.fontSize = 0 }) { Text("Par défaut") }
        }

        Section("Vidéos et cartes")
        Toggle("Afficher les vidéos YouTube et les cartes Google Maps", "Quand un email contient un lien vers l'une d'elles.", p.embedMedia) { p.embedMedia = it }
        if (p.embedMedia) Toggle("Les charger à l'ouverture de l'email", "Contacte YouTube ou Google. Sinon, un bouton les affiche à la demande.", p.embedAutoload) { p.embedAutoload = it }
        Section("Messages")
        Toggle("Toujours afficher les images distantes", "Elles peuvent prévenir l'expéditeur que vous avez ouvert l'email.", p.remoteImages) { p.remoteImages = it }
        Toggle("Logo des expéditeurs authentifiés", "Téléchargé depuis le domaine de l'expéditeur.", p.logos) { p.logos = it }
        Toggle("Notifications", "Android vérifie les nouveaux messages environ toutes les 15 minutes quand Epistola est fermé.", p.notifications) { p.notifications = it }
        Section("Expéditeurs acceptés")
        Text("Leurs emails classés en spam reviennent dans la boîte de réception, sur tous vos comptes. Un email dont l'adresse semble imitée y reste.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        p.accepted.sorted().forEach { a ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(a, Modifier.weight(1f)); IconButton({ p.accept(a, false) }) { Icon(Icons.Outlined.Close, "Retirer $a") } }
        }
        var sender by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(sender, { sender = it }, Modifier.weight(1f), label = { Text("Adresse email") }, singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email))
            TextButton({ addressKey(sender)?.let { vm.accept(it, true) }; sender = "" }, enabled = addressKey(sender) != null) { Text("Ajouter") }
        }
        Section("À propos")
        Text("Epistola ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold)
        Text("Logiciel libre inspiré de Geary, non affilié au projet Geary ni à GNOME.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ about(About.LICENSES) }) { Text("Licences") }
            OutlinedButton({ about(About.PRIVACY) }) { Text("Confidentialité") }
        }
    }
}

@Composable internal fun Page(title: String, close: (() -> Unit)?, scroll: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).pointerInput(Unit) {}.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (close != null) IconButton(close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Retour") }
            Text(title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.widthIn(max = 780.dp).fillMaxWidth().weight(1f).verticalScroll(scroll).padding(horizontal = 24.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), content = content)
    }
}
@Composable internal fun Section(t: String) = Text(t, Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
@Composable private fun Toggle(t: String, d: String, on: Boolean, set: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Text(t); Text(d, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(on, set)
}

/** Petit aperçu d'un thème, comme dans les Préférences de Geary. */
@Composable private fun Preview(t: Palette) = Canvas(Modifier.size(104.dp, 66.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Color.Gray.copy(alpha = .45f), RoundedCornerShape(8.dp))) {
    val u = size.width / 104f
    fun r(c: Color, x: Float, y: Float, w: Float, h: Float, k: Float) = drawRoundRect(c, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(k * u))
    drawRect(t.bg); r(t.accent, 7f, 12f, 22f, 7f, 3.5f)
    for (i in 1..3) r(t.text.copy(alpha = .35f), 7f, 13f + i * 12, 22f - i * 3, 4f, 2f)
    r(t.surface, 35f, 7f, 62f, 52f, 5f); r(t.accent, 39f, 11f, 54f, 14f, 4f); r(t.onAccent.copy(alpha = .9f), 44f, 16f, 31f, 4f, 2f)
    for (i in 0..1) { r(t.text.copy(alpha = .75f), 44f, 31f + i * 13, 24f, 3f, 1.5f); r(t.text.copy(alpha = .3f), 44f, 36f + i * 13, 41f, 3f, 1.5f) }
}

private class Provider(val domains: List<String>, val imap: String, val smtp: String, val smtpPort: Int = 465, val help: String? = null, val url: String? = null)
private val providers = listOf(
    Provider(listOf("gmail.com", "googlemail.com"), "imap.gmail.com", "smtp.gmail.com", help = "Gmail demande un mot de passe d'application (16 lettres), pas votre mot de passe Google. La validation en deux étapes doit être activée.", url = "https://myaccount.google.com/apppasswords"),
    Provider(listOf("outlook.com", "outlook.fr", "hotmail.com", "hotmail.fr", "live.com", "live.fr", "msn.com"), "outlook.office365.com", "smtp-mail.outlook.com", 587, "Microsoft n'accepte plus les mots de passe dans les logiciels de messagerie : ces comptes ne fonctionnent pas encore dans cette version."),
    Provider(listOf("yahoo.com", "yahoo.fr", "ymail.com"), "imap.mail.yahoo.com", "smtp.mail.yahoo.com", help = "Yahoo demande un mot de passe d'application.", url = "https://login.yahoo.com/account/security"),
    Provider(listOf("icloud.com", "me.com", "mac.com"), "imap.mail.me.com", "smtp.mail.me.com", 587, "iCloud demande un mot de passe pour application.", "https://account.apple.com/"),
    Provider(listOf("orange.fr", "wanadoo.fr"), "imap.orange.fr", "smtp.orange.fr"), Provider(listOf("free.fr"), "imap.free.fr", "smtp.free.fr"),
    Provider(listOf("sfr.fr", "neuf.fr"), "imap.sfr.fr", "smtp.sfr.fr"), Provider(listOf("laposte.net"), "imap.laposte.net", "smtp.laposte.net"),
    Provider(listOf("gmx.com", "gmx.fr"), "imap.gmx.com", "mail.gmx.com"), Provider(listOf("bbox.fr"), "imap.bbox.fr", "smtp.bbox.fr"),
)

@Composable fun AccountScreen(vm: MainViewModel, a: Account?, close: (() -> Unit)?) {
    val scope = rememberCoroutineScope(); val ctx = LocalContext.current
    var email by remember { mutableStateOf(a?.email ?: "") }; var password by remember { mutableStateOf(a?.password ?: "") }; var sender by remember { mutableStateOf(a?.sender ?: vm.accounts?.firstOrNull()?.sender ?: "") }
    var name by remember { mutableStateOf(a?.name ?: "") }; var user by remember { mutableStateOf(a?.user ?: "") }; var signature by remember { mutableStateOf(a?.signature ?: "") }
    var ih by remember { mutableStateOf(a?.imap?.host ?: "") }; var ip by remember { mutableStateOf("${a?.imap?.port ?: 993}") }; var isec by remember { mutableStateOf(a?.imap?.security ?: Security.SSL) }
    var sh by remember { mutableStateOf(a?.smtp?.host ?: "") }; var sp by remember { mutableStateOf("${a?.smtp?.port ?: 465}") }; var ssec by remember { mutableStateOf(a?.smtp?.security ?: Security.SSL) }
    var advanced by remember { mutableStateOf(a != null) }; var touched by remember { mutableStateOf(a != null) }
    var busy by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var show by remember { mutableStateOf(false) }; var remove by remember { mutableStateOf(false) }
    val domain = email.substringAfter('@', "").trim().lowercase()
    var auth by remember { mutableStateOf(a?.auth ?: "") }
    var picked by remember { mutableStateOf<String?>(null) } // compte Google choisi, y compris avec un domaine d'entreprise
    var hint by remember { mutableStateOf<String?>(null) }
    val gmail = providers[0]
    val provider = providers.firstOrNull { domain in it.domains } ?: gmail.takeIf { picked != null && email.trim() == picked }
    val consent = remember { arrayOfNulls<CompletableDeferred<Unit>>(1) }
    val showConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { consent[0]?.complete(Unit) }

    suspend fun save() {
        val e = email.trim()
        busy = true; error = null
        try {
            if (auth.isNotEmpty()) ctx.app.deviceAccounts.authorize(a?.user ?: e) { window ->
                val closed = CompletableDeferred<Unit>(); consent[0] = closed; showConsent.launch(window); closed.await()
            }
            // Google affiche ses mots de passe d'application avec des espaces, qui n'en font pas partie
            val pw = if (auth.isNotEmpty()) "" else if (provider === gmail) password.replace(" ", "") else password
            val google = auth.isNotEmpty() && a == null
            vm.saveAccount((a ?: Account(0, "", "", "", Server("", 0, isec), Server("", 0, ssec), "", "")).copy(name = name.ifBlank { e }, email = e, sender = sender.trim(),
                imap = if (google) Server(gmail.imap, 993, Security.SSL) else Server(ih.trim(), ip.toIntOrNull() ?: 993, isec),
                smtp = if (google) Server(gmail.smtp, gmail.smtpPort, Security.SSL) else Server(sh.trim(), sp.toIntOrNull() ?: 465, ssec),
                user = if (google) e else user.trim().ifBlank { e }, password = pw, signature = signature, auth = auth))
            close?.invoke()
        } catch (x: Exception) {
            if (x is kotlinx.coroutines.CancellationException) throw x
            error = x.message ?: explain(x)
            if (a == null) auth = "" // le formulaire reste utilisable avec un mot de passe
        } finally { busy = false }
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val chosen = r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return@rememberLauncherForActivityResult
        val type = r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
        error = null; hint = null; picked = null
        when {
            '@' !in chosen -> error = "« $chosen » n'est pas une adresse email. Choisissez un autre compte ou saisissez l'adresse."
            vm.accounts.orEmpty().any { it.email.equals(chosen, true) } -> error = "$chosen est déjà dans Epistola."
            type == DeviceAccounts.GOOGLE -> { email = chosen; picked = chosen; auth = type; scope.launch { save() } }
            else -> { email = chosen; hint = "Adresse reprise de l'appareil. Android ne transmet pas le mot de passe de ce compte : il reste à le saisir." }
        }
    }
    LaunchedEffect(domain, provider) {
        if (!touched && '.' in domain) {
            ih = provider?.imap ?: "imap.$domain"; sh = provider?.smtp ?: "smtp.$domain"; ip = "993"; isec = Security.SSL
            sp = "${provider?.smtpPort ?: 465}"; ssec = if (provider?.smtpPort == 587) Security.STARTTLS else Security.SSL
        }
    }
    Page(if (a == null) "Ajouter un compte" else "Modifier le compte", close) {
        if (close == null) Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.epistola_logo), null, Modifier.size(96.dp)); Text("Bienvenue dans Epistola", style = MaterialTheme.typography.headlineSmall)
        }
        if (a == null) {
            Button({ try { choose.launch(ctx.app.deviceAccounts.chooser()) } catch (_: android.content.ActivityNotFoundException) { error = "Cet appareil ne propose pas de choisir un compte." } }, Modifier.fillMaxWidth(), enabled = !busy) {
                Icon(Icons.Outlined.AccountCircle, null); Text("  Choisir un compte de l'appareil")
            }
            Text("Pour un compte Google, aucun mot de passe à saisir. Sinon, remplissez le formulaire :", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            hint?.let { Text(it) }
        }
        @Composable fun field(l: String, v: String, k: KeyboardType = KeyboardType.Text, secret: Boolean = false, m: Modifier = Modifier.fillMaxWidth(), lines: Int = 1, fill: ContentType? = null, f: (String) -> Unit) =
            OutlinedTextField(v, f, if (fill != null) m.semantics { contentType = fill } else m, label = { Text(l) }, singleLine = lines == 1, minLines = lines, keyboardOptions = KeyboardOptions(keyboardType = k, autoCorrectEnabled = if (k == KeyboardType.Text) null else false),
                visualTransformation = if (secret && !show) PasswordVisualTransformation() else VisualTransformation.None,
                trailingIcon = if (secret) { { IconButton({ show = !show }) { Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "Masquer" else "Afficher") } } } else null)
        field("Votre nom", sender) { sender = it }
        field("Adresse email", email, KeyboardType.Email, fill = ContentType.EmailAddress) { email = it }
        if (auth.isNotEmpty()) Text("Connexion par le compte Google de l'appareil, sans mot de passe.") else provider?.help?.let { h -> Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = .14f), RoundedCornerShape(8.dp)).padding(12.dp)) { Text(h); provider.url?.let { u -> TextButton({ openLink(ctx, vm, u) }) { Text("Créer ce mot de passe") } } } }
        if (auth.isEmpty()) field("Mot de passe", password, KeyboardType.Password, true, fill = ContentType.Password) { password = it }
        TextButton({ advanced = !advanced }) { Icon(if (advanced) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null); Text("Serveurs et options") }
        if (advanced) {
            @Composable fun server(t: String, h: String, p: String, s: Security, set: (String, String, Security) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                field(t, h, KeyboardType.Uri, m = Modifier.weight(1f)) { set(it, p, s) }; field("Port", p, KeyboardType.Number, m = Modifier.width(96.dp)) { set(h, it.filter(Char::isDigit), s) }
                var o by remember { mutableStateOf(false) }
                Box { OutlinedButton({ o = true }) { Text(if (s == Security.NONE) "Aucun" else s.label) }; DropdownMenu(o, { o = false }) { Security.entries.forEach { x -> DropdownMenuItem({ Text(x.label) }, { set(h, p, x); o = false }) } } }
            }
            server("Réception (IMAP)", ih, ip, isec) { h, p, s -> touched = true; ih = h; ip = p; isec = s }
            server("Envoi (SMTP)", sh, sp, ssec) { h, p, s -> touched = true; sh = h; sp = p; ssec = s }
            if (isec == Security.NONE || ssec == Security.NONE) Text("Sans chiffrement, votre mot de passe et vos emails circulent en clair sur le réseau.", color = MaterialTheme.colorScheme.error)
            if (auth.isEmpty()) field("Identifiant (l'adresse email par défaut)", user) { user = it }
            field("Nom du compte dans Epistola", name) { name = it }
            field("Signature", signature, lines = 3) { signature = it }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Button({ scope.launch { save() } }, enabled = !busy && '@' in email && (password.isNotEmpty() || auth.isNotEmpty()) && ih.isNotBlank() && sh.isNotBlank()) { Text(if (busy) "Vérification…" else if (a == null) "Ajouter" else "Enregistrer") }
            if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            Spacer(Modifier.weight(1f))
            if (a != null) TextButton({ remove = true }) { Text("Retirer ce compte", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (remove && a != null) AlertDialog({ remove = false }, { TextButton({ remove = false; vm.removeAccount(a); close?.invoke() }) { Text("Retirer") } }, dismissButton = { TextButton({ remove = false }) { Text("Annuler") } },
        title = { Text("Retirer « ${a.name} » ?") }, text = { Text("Les emails sont effacés de l'appareil, pas du serveur.") })
}
