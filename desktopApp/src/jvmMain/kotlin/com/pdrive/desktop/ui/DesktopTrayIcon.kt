package com.pdrive.desktop.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter

/**
 * Programmatic vector tray icon in Personal Cloud Drive's #2563EB accent
 * so the Windows System Tray icon always renders cleanly without external bitmap assets.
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
        // Stylized cloud / vault bar emblem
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
