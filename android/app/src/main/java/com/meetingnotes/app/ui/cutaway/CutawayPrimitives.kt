package com.meetingnotes.app.ui.cutaway

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared printing inks. Page surfaces and text still follow the selected light/dark theme. */
object CutawayPalette {
    val Paper = Color(0xFFF3F0E7)
    val Ink = Color(0xFF141412)
    val Dark = Color(0xFF23231E)
    val Muted = Color(0xFF66645B)
    val Spectrum = listOf(
        Color(0xFFE4572E), Color(0xFFF28C28), Color(0xFFF2C230), Color(0xFF3FA34D),
        Color(0xFF2A9D8F), Color(0xFF3A6EA5), Color(0xFF7B4B94), Color(0xFFD6457A),
    )
}

@Composable
fun CutawayCaption(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text(
        text, modifier, color = color, fontFamily = FontFamily.Monospace,
        fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.65.sp,
    )
}

@Composable
fun CutawayRule(modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onBackground
    Spacer(modifier.fillMaxWidth().height(1.dp).background(ink.copy(alpha = 0.22f)))
}

@Composable
fun CutawayIconButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** A line of printed spectrum, reserved for an active specimen or an actual selection. */
@Composable
fun CutawaySpectrum(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(3.dp)) {
        CutawayPalette.Spectrum.forEachIndexed { index, color ->
            drawRect(color, Offset(size.width * index / 8, 0f), androidx.compose.ui.geometry.Size(size.width / 8 + 1, size.height))
        }
    }
}

@Composable
fun CutawayIndexLink(
    number: String,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 70.dp).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CutawayCaption(number, Modifier.width(28.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = ink, fontSize = 19.sp, fontWeight = FontWeight.Medium)
                if (!detail.isNullOrBlank()) CutawayCaption(detail)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = ink, modifier = Modifier.size(19.dp))
        }
        CutawayRule()
    }
}

data class CutawayNavItem(val route: String, val label: String, val icon: ImageVector)

@Composable
fun CutawayNavigation(
    items: List<CutawayNavItem>,
    selectedRoute: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    rail: Boolean = false,
) {
    val paper = if (dark) CutawayPalette.Dark else MaterialTheme.colorScheme.background
    val ink = if (dark) CutawayPalette.Paper else MaterialTheme.colorScheme.onBackground
    val line = ink.copy(alpha = 0.25f)
    val cell: @Composable (Int, CutawayNavItem) -> Unit = { index, item ->
        val selected = selectedRoute == item.route
        Column(
            Modifier.then(if (rail) Modifier.width(86.dp) else Modifier)
                .heightIn(min = 72.dp)
                .selectable(selected, role = Role.Tab, onClick = { onSelect(item.route) })
                .padding(top = 8.dp, bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(Modifier.width(30.dp).height(3.dp)) {
                if (selected) CutawaySpectrum(Modifier.fillMaxSize())
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text((index + 1).toString().padStart(2, '0'), color = ink.copy(alpha = if (selected) 1f else 0.5f),
                    fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Icon(item.icon, contentDescription = null, tint = ink.copy(alpha = if (selected) 1f else 0.55f), modifier = Modifier.size(19.dp))
            }
            Text(item.label, color = ink.copy(alpha = if (selected) 1f else 0.65f), fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
    if (rail) {
        Column(modifier.fillMaxHeight().background(paper).drawBehind {
            drawLine(line, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx())
        }.selectableGroup().padding(top = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CutawayCaption("聆序", color = ink)
            Spacer(Modifier.height(32.dp))
            items.forEachIndexed { index, item -> cell(index, item) }
        }
    } else {
        Row(modifier.fillMaxWidth().background(paper).drawBehind {
            drawLine(line, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
        }.selectableGroup().navigationBarsPadding().padding(horizontal = 10.dp)) {
            items.forEachIndexed { index, item -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { cell(index, item) } }
        }
    }
}
