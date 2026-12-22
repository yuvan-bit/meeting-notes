package com.meetingnotes.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.delay

/** System-bar, cutout and IME insets that stay inside the visible screen. */
internal data class DialogWindowInsets(
    val left: Dp = 0.dp,
    val top: Dp = 0.dp,
    val right: Dp = 0.dp,
    val bottom: Dp = 0.dp,
) {
    fun asPaddingValues(): PaddingValues = PaddingValues(start = left, top = top, end = right, bottom = bottom)
}

/**
 * Reads insets directly from the dialog and Activity windows.
 *
 * Compose's WindowInsets.* report 0 inside edge-to-edge Dialog windows after the
 * targetSdk 35 migration, which pushes bottom action rows under the gesture bar
 * and lets the keyboard cover text fields. Polling the raw window insets keeps
 * navigation-bar and IME padding correct for every full-screen dialog.
 */
@Composable
internal fun rememberDialogWindowInsets(): DialogWindowInsets {
    val view = LocalView.current
    val density = LocalDensity.current
    val activity = remember(view) { view.context.findActivity() }
    var insets by remember(view) { mutableStateOf(readDialogWindowInsets(view, activity, density)) }
    LaunchedEffect(view, activity, density) {
        while (true) {
            val current = readDialogWindowInsets(view, activity, density)
            if (current != insets) insets = current
            delay(250)
        }
    }
    return insets
}

private fun readDialogWindowInsets(view: View, activity: Activity?, density: Density): DialogWindowInsets {
    val roots = listOfNotNull(
        runCatching { view.rootView }.getOrNull(),
        activity?.window?.decorView,
    ).distinct()
    var left = 0
    var top = 0
    var right = 0
    var bottom = 0
    var imeBottom = 0
    for (root in roots) {
        val windowInsets = runCatching { ViewCompat.getRootWindowInsets(root) }.getOrNull() ?: continue
        val bars = windowInsets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        left = maxOf(left, bars.left)
        top = maxOf(top, bars.top)
        right = maxOf(right, bars.right)
        bottom = maxOf(bottom, bars.bottom)
        imeBottom = maxOf(imeBottom, windowInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
    }
    return with(density) {
        DialogWindowInsets(
            left = left.toDp(),
            top = top.toDp(),
            right = right.toDp(),
            bottom = maxOf(bottom, imeBottom).toDp(),
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
