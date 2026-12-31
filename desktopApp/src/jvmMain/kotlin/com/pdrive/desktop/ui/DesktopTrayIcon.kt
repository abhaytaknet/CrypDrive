package com.pdrive.desktop.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image as SkiaImage

/**
 * Loads the official CrypDrive logo assets from JVM resources (used for Window icon,
 * System Tray icon, Sidebar, Onboarding, and Lock Screen), with a vector fallback.
 */
object DesktopBrandAssets {
    val windowIconBitmap: ImageBitmap? by lazy { loadBitmap("/crypdrive_icon.png") }
    val trayIconBitmap: ImageBitmap? by lazy { loadBitmap("/crypdrive_tray.png") }

    val windowIconPainter: Painter by lazy {
        windowIconBitmap?.let { BitmapPainter(it) } ?: DesktopTrayIcon
    }

    val trayIconPainter: Painter by lazy {
        trayIconBitmap?.let { BitmapPainter(it) } ?: DesktopTrayIcon
    }

    private fun loadBitmap(resourcePath: String): ImageBitmap? {
        return runCatching {
            val stream = DesktopBrandAssets::class.java.getResourceAsStream(resourcePath) ?: return null
            val bytes = stream.use { it.readBytes() }
            SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()
    }
}

/**
 * Fallback programmatic vector icon in CrypDrive's #2563EB accent.
 */
object DesktopTrayIcon : Painter() {
    override val intrinsicSize: Size = Size(64f, 64f)

    override fun DrawScope.onDraw() {
        drawRoundRect(
            color = Color(0xFF2563EB),
            topLeft = Offset(4f, 4f),
            size = Size(size.width - 8f, size.height - 8f),
            cornerRadius = CornerRadius(14f, 14f)
        )
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(size.width * 0.22f, size.height * 0.48f),
            size = Size(size.width * 0.56f, size.height * 0.22f),
            cornerRadius = CornerRadius(8f, 8f)
        )
        drawCircle(
            color = Color.White,
            radius = size.width * 0.16f,
            center = Offset(size.width * 0.44f, size.height * 0.42f)
        )
        drawCircle(
            color = Color.White,
            radius = size.width * 0.12f,
            center = Offset(size.width * 0.62f, size.height * 0.46f)
        )
    }
}
