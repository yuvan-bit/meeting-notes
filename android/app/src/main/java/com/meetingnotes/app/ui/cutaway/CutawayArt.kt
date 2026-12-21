package com.meetingnotes.app.ui.cutaway

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** An original, clinical signal instrument; intentionally graphic rather than a copied reference. */
@Composable
fun CutawayIris(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    dark: Boolean = false,
    progress: Float = 0f,
    rayLength: Float = 1f,
) {
    val paper = if (dark) CutawayPalette.Dark else Color(0xFFFAF8F1)
    val ink = if (dark) CutawayPalette.Paper else CutawayPalette.Ink
    Canvas(modifier.aspectRatio(1f).semantics { contentDescription = "原创偏心虹膜仪表与光谱读数" }) {
        val unit = size.minDimension
        val c = Offset(size.width * 0.48f, size.height * 0.50f)
        val r = unit * 0.435f
        // Broken hairline registration rings.
        listOf(.99f, .84f, .64f, .46f).forEachIndexed { i, f ->
            drawCircle(ink.copy(alpha = if (i == 0) .56f else .31f), r * f, c, style = Stroke((if (i == 0) 1.5f else 1f).dp.toPx()))
        }
        drawArc(ink, -74f, 55f, false, Offset(c.x-r, c.y-r), Size(r*2,r*2), style=Stroke(2.dp.toPx()))
        drawArc(ink, 122f, 38f, false, Offset(c.x-r*.84f,c.y-r*.84f),Size(r*1.68f,r*1.68f),style=Stroke(2.dp.toPx()))
        // Outer perforation ring, interrupted at the registration seam.
        repeat(54) { i ->
            if (i !in 14..19) {
                val a = (i * 360f / 54f - 90f) * (PI / 180.0)
                val dot = Offset(c.x + cos(a).toFloat()*r*.94f, c.y + sin(a).toFloat()*r*.94f)
                drawCircle(ink.copy(alpha = .83f), if (i % 3 == 0) 2.15.dp.toPx() else 1.65.dp.toPx(), dot)
            }
        }
        // Instrument data is achromatic until the actual active/selected reading.
        repeat(48) { i ->
            val a = (i * 360f / 48f - 90f) * (PI / 180.0)
            val radius = r * .68f
            val point = Offset(c.x + cos(a).toFloat()*radius, c.y + sin(a).toFloat()*radius)
            val color = if (active && (i * 100 / 48) <= (progress.coerceIn(0f,1f)*100).toInt())
                CutawayPalette.Spectrum[(i * 8 / 48).coerceIn(0,7)] else ink.copy(alpha=.57f)
            drawCircle(color, 2.05.dp.toPx(), point)
        }
        // Eight hand-indexed rectangular spill bars.
        val barAngles = listOf(-8f, 4f, 16f, 28f, 40f, 52f, 64f, 76f)
        barAngles.forEachIndexed { index, deg ->
            val a = deg * (PI / 180.0)
            val start = r * .98f
            val length = r * listOf(.35f,.47f,.31f,.57f,.43f,.62f,.37f,.52f)[index] * rayLength.coerceIn(.35f, 1.5f)
            val p1 = Offset(c.x + cos(a).toFloat()*start, c.y + sin(a).toFloat()*start)
            val p2 = Offset(c.x + cos(a).toFloat()*(start+length), c.y + sin(a).toFloat()*(start+length))
            drawLine(CutawayPalette.Spectrum[index],p1,p2,strokeWidth=unit*.055f,cap=StrokeCap.Butt)
        }
        // Off-register cut: saturated internal bands emerge only inside the specimen.
        val irisCenter = Offset(c.x-unit*.006f,c.y+unit*.004f)
        val irisBands = listOf(.255f,.223f,.191f,.159f,.127f,.095f,.063f,.031f)
        irisBands.forEachIndexed { index, radius ->
            drawCircle(CutawayPalette.Spectrum[index], r * radius, irisCenter)
        }
        drawCircle(ink, r*.021f, irisCenter)
        drawCircle(paper, r*.009f, irisCenter)
        drawCircle(CutawayPalette.Spectrum[7],r*.005f,irisCenter)
        // Registration marks.
        for (i in 0..4) {
            val x = size.width*.74f + i*unit*.028f
            drawLine(ink.copy(alpha=.65f),Offset(x,size.height*.91f),Offset(x,size.height*(if(i==0||i==4).94f else .925f)),unit*.006f)
        }
    }
}

/** Abstract face/record cross section: hand-drawn contour, striped interior, spectral nucleus. */
@Composable
fun CutawayPlateArt(modifier: Modifier = Modifier, variant: Int = 0) {
    val ink = MaterialTheme.colorScheme.onBackground
    Canvas(modifier.aspectRatio(1.13f).semantics { contentDescription = "原创手绘式剖面标本插画" }) {
        val w=size.width; val h=size.height
        val line=1.15.dp.toPx()
        // A small paper collage sits under the drawing, like a registration
        // fragment pasted onto a printed plate.
        val collage = Path().apply {
            moveTo(w*.04f,h*.70f); lineTo(w*.18f,h*.65f); lineTo(w*.28f,h*.72f)
            lineTo(w*.24f,h*.92f); lineTo(w*.08f,h*.89f); lineTo(w*.04f,h*.70f)
        }
        drawPath(collage, Color(0xFFD7C8D8))
        drawPath(collage, Color(0xFF516B96).copy(alpha=.72f), style=Stroke(line*.75f))
        repeat(5) { i ->
            val x=w*(.075f+i*.03f)
            drawLine(CutawayPalette.Spectrum[(i+5).mod(8)].copy(alpha=.82f),Offset(x,h*.72f),Offset(x-w*.025f,h*.87f),line*1.7f)
        }
        // Collage registration strokes and imperfect anatomical contour.
        val head=Path().apply {
            moveTo(w*.19f,h*.11f); cubicTo(w*.10f,h*.25f,w*.14f,h*.49f,w*.24f,h*.61f)
            cubicTo(w*.28f,h*.68f,w*.25f,h*.77f,w*.32f,h*.84f)
            cubicTo(w*.44f,h*.94f,w*.65f,h*.89f,w*.70f,h*.77f)
            cubicTo(w*.80f,h*.70f,w*.83f,h*.60f,w*.77f,h*.53f)
            cubicTo(w*.87f,h*.39f,w*.77f,h*.20f,w*.66f,h*.13f)
            cubicTo(w*.53f,h*.03f,w*.30f,h*.04f,w*.19f,h*.11f)
        }
        // Offset blue/red contour strokes carry the slightly misregistered,
        // hand-assembled feeling of the reference cover without copying it.
        withTransform({ translate(left = w*.009f, top = h*.006f) }) {
            drawPath(head, Color(0xFF9B4251).copy(alpha=.48f), style=Stroke(line*1.35f))
        }
        withTransform({ translate(left = -w*.005f, top = h*.009f) }) {
            drawPath(head, Color(0xFF516B96).copy(alpha=.42f), style=Stroke(line*.8f))
        }
        drawPath(head,ink.copy(alpha=.83f),style=Stroke(line, pathEffect=PathEffect.cornerPathEffect(1.dp.toPx())))
        val inset=Path().apply {
            moveTo(w*.24f,h*.23f); cubicTo(w*.37f,h*.14f,w*.61f,h*.16f,w*.69f,h*.28f)
            lineTo(w*.61f,h*.41f); cubicTo(w*.48f,h*.35f,w*.37f,h*.37f,w*.27f,h*.44f); close()
        }
        drawPath(inset, Color(0xFFE7E0D1))
        drawPath(inset,ink.copy(alpha=.72f),style=Stroke(line))
        withTransform({ translate(left = w*.006f, top = -h*.004f) }) {
            drawPath(inset, Color(0xFF9B4251).copy(alpha=.44f), style=Stroke(line*.8f))
        }
        // Bent zebra channels: the inner stratum of this particular specimen.
        repeat(7) { i ->
            val y=h*(.235f+i*.027f)
            val p=Path().apply { moveTo(w*.31f,y); cubicTo(w*.39f,y-h*.025f,w*.56f,y+h*.024f,w*.66f,y+h*.035f) }
            drawPath(p, ink, style = Stroke(if (i % 2 == 0) line * 2.0f else line, cap = StrokeCap.Square))
        }
        // Pencil-like cross hatching where the inner cut meets the paper.
        repeat(8) { i ->
            val x=w*(.30f+i*.035f)
            drawLine(ink.copy(alpha=.48f),Offset(x,h*.43f),Offset(x+w*.035f,h*.49f),line*.65f)
        }
        // A second independent, watercolour-like iris cut.
        val iris=Offset(w*.65f,h*.58f); val radius=w*.105f
        drawOval(Color(0xFFEADBC9),topLeft=Offset(iris.x-radius*1.42f,iris.y-radius*.80f),size=Size(radius*2.84f,radius*1.60f))
        drawOval(ink,topLeft=Offset(iris.x-radius*1.42f,iris.y-radius*.80f),size=Size(radius*2.84f,radius*1.60f),style=Stroke(line))
        listOf(1f,.79f,.58f,.37f,.17f).forEachIndexed{idx,f->drawOval(CutawayPalette.Spectrum[(idx+variant).mod(8)],topLeft=Offset(iris.x-radius*f*1.42f,iris.y-radius*f*.8f),size=Size(radius*f*2.84f,radius*f*1.60f))}
        drawOval(ink,topLeft=Offset(iris.x-radius*.19f,iris.y-radius*.20f),size=Size(radius*.38f,radius*.40f))
        // Thread-like red/blue branches and small ink droplets.
        repeat(5) { i ->
            val sx=w*(.24f+i*.055f); val sy=h*.51f
            val path=Path().apply { moveTo(sx,sy); cubicTo(sx-w*.04f,sy+h*.10f,sx+w*.10f,sy+h*.07f,sx+w*.15f,sy+h*.17f) }
            drawPath(path,if(i%2==0)Color(0xFF9B4251)else Color(0xFF516B96),style=Stroke(line,cap=StrokeCap.Round))
        }
        drawCircle(ink, w*.014f, Offset(w*.17f,h*.84f)); drawCircle(ink.copy(alpha=.72f),w*.009f,Offset(w*.12f,h*.78f))
        drawCircle(ink.copy(alpha=.55f),w*.006f,Offset(w*.81f,h*.82f))
        // Fine specimen leaders and marginal ticks.
        drawLine(ink.copy(alpha=.65f),Offset(w*.73f,h*.26f),Offset(w*.91f,h*.18f),line)
        drawLine(ink.copy(alpha=.65f),Offset(w*.78f,h*.18f),Offset(w*.91f,h*.18f),line)
        repeat(6) { i -> val y=h*(.30f+i*.045f); drawLine(ink.copy(alpha=.65f),Offset(w*.84f,y),Offset(w*(if(i%2==0).92f else .89f),y),line*.7f) }
    }
}

/** An archive leaf: ruled paper, a clipped sound line, and one spectral listening point. */
@Composable
fun CutawayNoteMark(modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onBackground
    Canvas(modifier.aspectRatio(1.13f).semantics { contentDescription = "手绘归档纸页与声音标记" }) {
        val w = size.width
        val h = size.height
        val line = 1.15.dp.toPx()
        val back = Path().apply {
            moveTo(w * .12f, h * .18f)
            lineTo(w * .72f, h * .10f)
            lineTo(w * .86f, h * .78f)
            lineTo(w * .24f, h * .91f)
            close()
        }
        drawPath(back, Color(0xFFD7C8D8))
        drawPath(back, Color(0xFF516B96).copy(alpha = .7f), style = Stroke(line * .8f))

        val leaf = Path().apply {
            moveTo(w * .18f, h * .12f)
            lineTo(w * .70f, h * .17f)
            lineTo(w * .82f, h * .81f)
            lineTo(w * .26f, h * .89f)
            close()
        }
        withTransform({ translate(left = w * .008f, top = h * .007f) }) {
            drawPath(leaf, Color(0xFF9B4251).copy(alpha = .5f), style = Stroke(line * 1.35f))
        }
        drawPath(leaf, Color(0xFFFAF8F1), style = Stroke(line * 1.3f))
        drawPath(leaf, ink.copy(alpha = .8f), style = Stroke(line))

        // A dog-eared corner makes the artifact read as a paper record, not another anatomy plate.
        val fold = Path().apply {
            moveTo(w * .64f, h * .16f)
            lineTo(w * .70f, h * .17f)
            lineTo(w * .72f, h * .29f)
            close()
        }
        drawPath(fold, Color(0xFFEADBC9))
        drawPath(fold, ink.copy(alpha = .58f), style = Stroke(line * .75f))

        repeat(5) { index ->
            val y = h * (.30f + index * .075f)
            val right = if (index == 2) w * .53f else w * .68f
            drawLine(
                ink.copy(alpha = if (index == 0) .88f else .57f),
                Offset(w * .29f, y),
                Offset(right, y + (index % 2) * h * .009f),
                if (index == 0) line * 1.8f else line * .8f,
            )
        }

        // The sound trace escapes the margin and ends at a small chromatic listening eye.
        repeat(4) { index ->
            val y = h * (.73f + index * .025f)
            val trace = Path().apply {
                moveTo(w * .17f, y)
                cubicTo(w * .31f, y - h * .08f, w * .38f, y + h * .04f, w * .50f, y - h * .02f)
            }
            drawPath(
                trace,
                CutawayPalette.Spectrum[(index + 6).mod(8)].copy(alpha = .86f),
                style = Stroke(line * (if (index == 1) 1.35f else .8f)),
            )
        }
        val eye = Offset(w * .68f, h * .64f)
        val radius = w * .075f
        listOf(1f, .72f, .44f).forEachIndexed { index, scale ->
            drawCircle(
                if (index == 0) Color(0xFFEADBC9) else CutawayPalette.Spectrum[index + 1],
                radius * scale,
                eye,
            )
        }
        drawCircle(ink, radius * .18f, eye)
        drawCircle(ink.copy(alpha = .65f), w * .009f, Offset(w * .87f, h * .86f))
    }
}

/** A weekly timetable glyph: grid paper with one live cell under the lens. */
@Composable
fun CutawayScheduleMark(modifier: Modifier = Modifier, variant: Int = 4) {
    val ink = MaterialTheme.colorScheme.onBackground
    Canvas(modifier.semantics { contentDescription = "课表标本格，当前课程时段已标记" }) {
        val left = size.width * .12f
        val top = size.height * .12f
        val gridW = size.width * .72f
        val gridH = size.height * .73f
        val colW = gridW / 7f
        val rowH = gridH / 5f
        repeat(8) { col ->
            val x = left + col * colW
            drawLine(ink.copy(alpha = if (col == 0 || col == 7) .65f else .25f),
                Offset(x, top), Offset(x, top + gridH), if (col == 0 || col == 7) 1.15.dp.toPx() else .75.dp.toPx())
        }
        repeat(6) { row ->
            val y = top + row * rowH
            drawLine(ink.copy(alpha = if (row == 0 || row == 5) .65f else .25f),
                Offset(left, y), Offset(left + gridW, y), if (row == 0 || row == 5) 1.15.dp.toPx() else .75.dp.toPx())
        }
        val selected = Offset(left + colW * 2.08f, top + rowH * 1.08f)
        val cell = Size(colW * 1.85f, rowH * 1.8f)
        drawRect(CutawayPalette.Spectrum[variant.mod(8)], selected, cell)
        drawCircle(CutawayPalette.Paper.copy(alpha = .9f), size.minDimension * .065f,
            Offset(selected.x + cell.width * .5f, selected.y + cell.height * .5f))
        drawCircle(ink, size.minDimension * .029f, Offset(selected.x + cell.width * .5f, selected.y + cell.height * .5f))
        // Registration ticks break the neat grid at the margin.
        repeat(4) { tick ->
            val y = top + tick * size.height * .055f
            drawLine(ink.copy(alpha = .62f), Offset(left + gridW + 5.dp.toPx(), y),
                Offset(left + gridW + if (tick % 2 == 0) 18.dp.toPx() else 13.dp.toPx(), y), .8.dp.toPx())
        }
    }
}

/** Monochrome time ticks; the short spectral segment is the single active cut in the component. */
@Composable
fun CutawayTicks(progress: Float, modifier: Modifier = Modifier, count: Int = 28) {
    val ink = MaterialTheme.colorScheme.onBackground
    Canvas(modifier.fillMaxWidth().height(18.dp)) {
        val gap=size.width/count
        repeat(count) { i ->
            val h=if(i%4==0)size.height*.85f else size.height*.4f
            drawLine(ink.copy(alpha=.48f),Offset(i*gap+gap/2,size.height-h),Offset(i*gap+gap/2,size.height),1.dp.toPx())
        }
        val amount=progress.coerceIn(0f,1f)
        if(amount>0f) drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(CutawayPalette.Spectrum),size=Size(size.width*amount,size.height*.18f))
    }
}
