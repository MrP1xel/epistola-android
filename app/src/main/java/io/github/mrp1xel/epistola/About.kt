// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class About { LICENSES, PRIVACY }

private class Component(val name: String, val use: String, val license: String, val file: String)
private val components = listOf(
    Component("Epistola", "Cette application", "LGPL 2.1 ou ultérieure", "LGPL-2.1.txt"),
    Component("AndroidX et Jetpack Compose", "Interface, icônes Material, tâches de fond · The Android Open Source Project", "Apache 2.0", "Apache-2.0.txt"),
    Component("Kotlin et kotlinx.coroutines", "Langage · JetBrains s.r.o. et contributeurs", "Apache 2.0", "Apache-2.0.txt"),
    Component("AndroidSVG 1.4", "Logos au format SVG · Paul LeBeau, Cave Rock Software", "Apache 2.0", "Apache-2.0.txt"),
    Component("Jakarta Mail 1.6.7", "IMAP, SMTP et format des emails · Oracle et contributeurs, Eclipse Foundation", "EPL 2.0, ou GPL 2 avec exception Classpath", "JakartaMail.txt"),
    Component("jsoup 1.20.1", "Lecture du HTML · Jonathan Hedley", "MIT", "jsoup.txt"),
)

@Composable fun AboutScreen(what: About, close: () -> Unit) {
    var open by remember { mutableStateOf<Component?>(null) }
    BackHandler { if (open != null) open = null else close() }
    val c = open
    if (c != null) Page(c.name, { open = null }) { Asset("licenses/${c.file}") }
    else if (what == About.PRIVACY) Page("Confidentialité", close) { Asset("privacy.txt") }
    else Page("Licences", close) {
        Text("Epistola est un logiciel libre, inspiré du client de messagerie Geary (Yorba Foundation, Michael Gratton et contributeurs) et de sa version modifiée geary-customized. Il n'est affilié ni au projet Geary, ni à GNOME.")
        Text("Vous pouvez l'utiliser, le modifier et le redistribuer selon les termes de la licence LGPL 2.1 ou ultérieure. Il est fourni sans aucune garantie. Le code source est sur github.com/MrP1xel/epistola-android.")
        Section("Composants")
        components.forEach { x ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = x }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(x.name, fontWeight = FontWeight.Bold)
                    Text(x.use, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(x.license, style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.Outlined.ChevronRight, "Lire la licence")
            }
        }
    }
}

/** Un texte par paragraphe : une licence entière dans un seul Text serait lente à afficher. */
@Composable private fun Asset(path: String) {
    val ctx = LocalContext.current
    val parts = remember(path) { ctx.assets.open(path).bufferedReader().use { it.readText() }.split(Regex("\\n\\s*\\n")).map { it.trim('\n') }.filter { it.isNotBlank() } }
    parts.forEach { p -> if (p.startsWith("# ")) Section(p.drop(2)) else Text(p, style = MaterialTheme.typography.bodyMedium) }
}
