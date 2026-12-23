// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private class Tone(bg: Long, border: Long, text: Long, step: Long) { val bg = Color(bg); val border = Color(border); val text = Color(text); val step = Color(step) }
private val ON_ITS_WAY = Tone(0xFFFFF3D1, 0xFFE6C878, 0xFF6B4500, 0xFFE8890C)
private val DELIVERED = Tone(0xFFDCF3E5, 0xFF8FCFA9, 0xFF0F5132, 0xFF198754)
private val DELAYED = Tone(0xFFFDE2DF, 0xFFEBA69F, 0xFF8A1C12, 0xFFD13B2E)
private val CANCELLED = Tone(0xFFE9E9E9, 0xFFC4C4C4, 0xFF444444, 0xFF888888)
private val DONE = Color(0xFF1A8C54)
private val Parcel.tone get() = when { step == Step.DELIVERED -> DELIVERED; step == Step.CANCELLED -> CANCELLED; delayed -> DELAYED; else -> ON_ITS_WAY }

/** L'état du colis et ses quatre étapes, à la place de l'aperçu d'un email. */
@Composable fun ParcelPill(p: Parcel, modifier: Modifier = Modifier) {
    val t = p.tone
    Row(modifier.padding(top = 3.dp).background(t.bg, CircleShape).border(1.dp, t.border, CircleShape).padding(horizontal = 10.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(p.summary(LocalDate.now()), Modifier.weight(1f, fill = false), color = t.text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (p.step.reached > 0) Row(Modifier.padding(start = 8.dp), Arrangement.spacedBy(3.dp)) {
            repeat(4) { Box(Modifier.size(10.dp, 5.dp).background(if (it < p.step.reached) t.step else t.text.copy(alpha = .18f), CircleShape)) }
        }
    }
}

/** La boîte « Colis » : ceux qui sont en route, puis l'historique. */
@Composable fun ParcelsPane(vm: MainViewModel, list: LazyListState, phone: Boolean) {
    var history by rememberSaveable { mutableStateOf(false) }
    val p = vm.parcels
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Colis en cours", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
        if (p.active.isEmpty()) item {
            Text("Aucun colis en route. Ils apparaissent ici quand Amazon ou un transporteur vous écrit.", Modifier.padding(4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(p.active) { ParcelCard(vm, it, phone, true) }
        if (p.history.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { history = !history }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (history) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, if (history) "Replier" else "Déplier")
                Text("Historique (${p.history.size})", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
        }
        if (history) items(p.history.take(50)) { ParcelCard(vm, it, phone, false) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ParcelCard(vm: MainViewModel, p: Parcel, phone: Boolean, tracker: Boolean) {
    val shape = RoundedCornerShape(14.dp)
    val open = p.entries.any { "${it.acc}|${it.thread}" == vm.openKey }
    val bg = if (open) MaterialTheme.colorScheme.primaryContainer else if (phone) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxWidth().clip(shape).background(bg).clickable { vm.openParcel(p.entries.last()) }.padding(horizontal = 14.dp, vertical = 12.dp), Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.carrier, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            p.badge(LocalDate.now())?.let {
                val t = p.tone; val s = RoundedCornerShape(8.dp)
                Text(it, Modifier.background(t.bg, s).border(1.dp, t.border, s).padding(horizontal = 9.dp, vertical = 2.dp), color = t.text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
        }
        Text(p.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (tracker) Tracker(p)
        if (p.entries.size > 1) FlowRow(verticalArrangement = Arrangement.Center) {
            val small = MaterialTheme.typography.bodySmall; val c = MaterialTheme.colorScheme.onSurfaceVariant
            Text("${p.entries.size} mails regroupés : ", Modifier.padding(vertical = 8.dp), style = small, color = c)
            p.entries.forEachIndexed { i, e ->
                if (i > 0) Text(" → ", Modifier.padding(vertical = 8.dp), style = small, color = c)
                Text(e.notice.step.label.lowercase(), Modifier.clip(RoundedCornerShape(4.dp)).clickable { vm.openParcel(e) }.padding(vertical = 8.dp), style = small, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Commandé, expédié, en livraison, livré : un point par étape. */
@Composable private fun Tracker(p: Parcel) {
    val reached = p.step.reached
    val todo = MaterialTheme.colorScheme.onSurface.copy(alpha = .18f)
    Column(Modifier.padding(top = 6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(16.dp)) {
            val col = size.width / 4; val r = 6.dp.toPx(); val w = 3.dp.toPx(); val y = size.height / 2
            for (i in 0..3) {
                val x = col * (i + .5f)
                if (i < 3) drawLine(if (i + 1 < reached) DONE else todo, Offset(x + r, y), Offset(x + col - r, y), w)
                if (i < reached) drawCircle(DONE, r, Offset(x, y)) else drawCircle(todo, r - w / 2, Offset(x, y), style = Stroke(w))
            }
        }
        Row {
            listOf(Step.ORDERED, Step.SHIPPED, if (p.step == Step.READY_FOR_PICKUP) Step.READY_FOR_PICKUP else Step.OUT_FOR_DELIVERY, Step.DELIVERED).forEachIndexed { i, s ->
                Text(s.label, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (i < reached) FontWeight.Bold else FontWeight.Normal, color = if (i < reached) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
