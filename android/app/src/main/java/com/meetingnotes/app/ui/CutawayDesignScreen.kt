package com.meetingnotes.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meetingnotes.app.ui.cutaway.CutawayCaption
import com.meetingnotes.app.ui.cutaway.CutawayIris
import com.meetingnotes.app.ui.cutaway.CutawayNoteMark
import com.meetingnotes.app.ui.cutaway.CutawayPalette
import com.meetingnotes.app.ui.cutaway.CutawayPlateArt
import com.meetingnotes.app.ui.cutaway.CutawayRule
import com.meetingnotes.app.ui.cutaway.CutawayScheduleMark
import com.meetingnotes.app.ui.cutaway.CutawaySpectrum

/** A visual proposal overview; the product screens below it carry live data. */
@Composable
fun CutawayDesignScreen(onBack: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onBackground
    val largeType = LocalDensity.current.fontScale >= 1.5f
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            Modifier.align(Alignment.TopCenter).widthIn(max = 900.dp).fillMaxSize()
                .statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = ink)
                }
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    CutawayCaption("视觉系统 / 01", color = ink)
                    Text("剖象", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = ink)
                }
                if (!largeType) CutawayCaption("紙 · 墨 · 虹", color = ink)
            }
            CutawayRule()

            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 500.dp
                if (largeType) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        CutawayCaption("表层 / 内部", color = ink)
                        Text(
                            "剖开日常",
                            color = ink,
                            fontSize = 28.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            softWrap = false,
                        )
                        CutawayPlateArt(Modifier.fillMaxWidth().height(188.dp))
                    }
                } else if (wide) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(Modifier.weight(.78f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CutawayCaption("表层  /  内部", color = ink)
                            Text("剖开\n日常", color = ink, fontSize = 58.sp, lineHeight = 59.sp, fontWeight = FontWeight.Black)
                            CutawayCaption("录音 · 笔记 · 任务 · 课表", color = ink)
                        }
                        CutawayPlateArt(Modifier.weight(1.22f).height(300.dp))
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                            Column(Modifier.weight(1f)) {
                                CutawayCaption("表层  /  内部", color = ink)
                                Text("剖开日常", color = ink, fontSize = 43.sp, lineHeight = 50.sp, fontWeight = FontWeight.Black)
                            }
                            CutawayCaption("PLATE 01", color = ink)
                        }
                        CutawayPlateArt(Modifier.fillMaxWidth().height(238.dp))
                    }
                }
            }
            CutawayRule()

            Column(
                Modifier.fillMaxWidth().border(1.dp, ink.copy(alpha = .7f), RectangleShape)
                    .background(CutawayPalette.Dark).padding(horizontal = 15.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CutawayCaption("暗室 / 虹膜", color = CutawayPalette.Paper)
                    Spacer(Modifier.weight(1f))
                    CutawayCaption("LIVE", color = CutawayPalette.Paper.copy(alpha = .68f))
                }
                if (largeType) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CutawayIris(Modifier.size(92.dp), active = true, dark = true, progress = .62f)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("冷壳 / 热芯", color = CutawayPalette.Paper, fontSize = 14.sp, lineHeight = 19.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                            CutawayCaption("动作显影", color = CutawayPalette.Paper.copy(alpha = .72f))
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CutawayIris(Modifier.size(130.dp), active = true, dark = true, progress = .62f)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text("冷外壳\n热内部", color = CutawayPalette.Paper, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
                            CutawayCaption("光谱随动作显影", color = CutawayPalette.Paper.copy(alpha = .72f))
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("四个切面", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    CutawayCaption("01 — 04")
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PageTile("01", "声音", Modifier.weight(1f)) {
                            CutawayIris(Modifier.size(80.dp), active = true, dark = false, progress = .64f)
                        }
                        PageTile("02", "笔记", Modifier.weight(1f)) {
                            CutawayNoteMark(Modifier.size(width = 82.dp, height = 76.dp))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PageTile("03", "待办", Modifier.weight(1f)) { CutawayTodoSpecimen() }
                        PageTile("04", "课表", Modifier.weight(1f)) { CutawayScheduleSpecimen() }
                    }
                }
            }
            CutawaySpectrum(Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun PageTile(number: String, title: String, modifier: Modifier = Modifier, art: @Composable () -> Unit) {
    val ink = MaterialTheme.colorScheme.onBackground
    Column(
        modifier.fillMaxWidth().border(1.dp, ink.copy(alpha = .28f), RectangleShape)
            .semantics { contentDescription = "$number $title 页面样式" }
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CutawayCaption(number, color = ink.copy(alpha = .64f))
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.fillMaxWidth().height(90.dp), contentAlignment = Alignment.Center) { art() }
    }
}

@Composable
private fun CutawayTodoSpecimen() {
    val ink = MaterialTheme.colorScheme.onBackground
    Canvas(Modifier.size(width = 94.dp, height = 72.dp)) {
        val x = size.width * .22f
        drawLine(ink.copy(alpha = .5f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        repeat(3) { index ->
            val y = size.height * (.18f + index * .33f)
            drawCircle(if (index == 0) CutawayPalette.Spectrum[7] else ink, 3.dp.toPx(), Offset(x, y))
            drawLine(ink.copy(alpha = .58f), Offset(x + 9.dp.toPx(), y), Offset(size.width, y), 1.dp.toPx())
            if (index == 0) drawLine(CutawayPalette.Spectrum[7], Offset(x + 9.dp.toPx(), y + 5.dp.toPx()),
                Offset(size.width * .72f, y + 5.dp.toPx()), 2.dp.toPx())
        }
        drawCircle(ink, size.minDimension * .20f, Offset(size.width * .78f, size.height * .72f), style = Stroke(1.dp.toPx()))
        drawCircle(CutawayPalette.Spectrum[1], size.minDimension * .13f, Offset(size.width * .78f, size.height * .72f))
    }
}

@Composable
private fun CutawayScheduleSpecimen() {
    CutawayScheduleMark(Modifier.size(width = 104.dp, height = 70.dp))
}
