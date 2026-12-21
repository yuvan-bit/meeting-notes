package com.meetingnotes.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import com.meetingnotes.app.course.AcademicPortalDialog
import com.meetingnotes.app.ui.theme.MeetingTheme
import java.io.File

/** Isolated public-login smoke check. No scan, credentials, or app data access. */
class PortalQrInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        var activity: MainActivity? = null
        val result = runCatching {
            check(targetContext.packageName == "com.meetingnotes.app.portalprobe")
            activity = startActivitySync(Intent(targetContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as MainActivity
            runOnMainSync {
                activity!!.setContent {
                    MeetingTheme { AcademicPortalDialog(onClose = {}, onTable = { _, _ -> }) }
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 60_000
            var qrBounds: Rect? = null
            var waiting = false
            while (SystemClock.elapsedRealtime() < deadline) {
                val root = uiAutomation.rootInActiveWindow
                if (root != null) {
                    waiting = root.findAccessibilityNodeInfosByText("等待扫码").isNotEmpty()
                    qrBounds = findQr(root)
                    if (waiting && qrBounds != null) break
                }
                SystemClock.sleep(500)
            }
            check(waiting && qrBounds != null) { "Native QR did not reach waiting state in 60 seconds" }
            // Only save a redacted screenshot. The live QR is covered before writing.
            val screenshot = uiAutomation.takeScreenshot()
            if (screenshot != null) {
                val safe = screenshot.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                val canvas = Canvas(safe)
                val bounds = requireNotNull(qrBounds)
                val paint = Paint().apply { color = Color.WHITE }
                canvas.drawRect(bounds, paint)
                paint.apply { color = Color.DKGRAY; textSize = 34f; textAlign = Paint.Align.CENTER }
                canvas.drawText("QR REDACTED", bounds.exactCenterX(), bounds.exactCenterY(), paint)
                File(targetContext.getExternalFilesDir(null), "native-qr-redacted.png").outputStream().use {
                    safe.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                screenshot.recycle()
                safe.recycle()
            }
            // Keep polling long enough to cover the server's normal long-poll response.
            SystemClock.sleep(25_000)
            val root = uiAutomation.rootInActiveWindow
            check(root != null && root.findAccessibilityNodeInfosByText("等待扫码").isNotEmpty()) {
                "Native QR waiting status was lost after polling"
            }
        }
        runOnMainSync { activity?.finish() }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", if (result.isSuccess) "PASS native QR rendered, waiting status stable after live poll, screenshot redacted"
                else "FAIL " + result.exceptionOrNull()?.javaClass?.simpleName)
        })
    }

    private fun findQr(node: AccessibilityNodeInfo): Rect? {
        if (node.contentDescription?.toString() == "学校企业微信登录二维码") {
            return Rect().also { node.getBoundsInScreen(it) }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findQr(child)?.let { return it }
        }
        return null
    }
}
