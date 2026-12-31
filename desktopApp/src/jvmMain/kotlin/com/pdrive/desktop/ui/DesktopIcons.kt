package com.pdrive.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pdrive.shared.index.db.Nodes

enum class CrypIcon {
    DRIVE, PHOTOS, VIDEOS, RECENT, STARRED, TRASH, TRANSFERS,
    SEARCH, UPLOAD, GRID, LIST, SYNC, HELP, INFO, BACK, FORWARD, CLOSE, LOCK, SETTINGS, QR,
    FOLDER, FOLDER_OPEN, IMAGE, VIDEO, AUDIO, PDF, DOC, ARCHIVE, FILE
}

@Composable
fun DesktopVectorIcon(
    icon: CrypIcon,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    strokeWidth: Float = 1.8f
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = strokeWidth * (w / 24f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (icon) {
            CrypIcon.DRIVE -> {
                val p = Path().apply {
                    moveTo(w * 0.14f, h * 0.34f)
                    lineTo(w * 0.14f, h * 0.78f)
                    lineTo(w * 0.86f, h * 0.78f)
                    lineTo(w * 0.86f, h * 0.34f)
                    lineTo(w * 0.48f, h * 0.34f)
                    lineTo(w * 0.38f, h * 0.22f)
                    lineTo(w * 0.14f, h * 0.22f)
                    close()
                }
                drawPath(p, tint, style = stroke)
            }
            CrypIcon.FOLDER -> {
                val p = Path().apply {
                    moveTo(w * 0.14f, h * 0.28f)
                    lineTo(w * 0.14f, h * 0.78f)
                    lineTo(w * 0.86f, h * 0.78f)
                    lineTo(w * 0.86f, h * 0.34f)
                    lineTo(w * 0.50f, h * 0.34f)
                    lineTo(w * 0.40f, h * 0.22f)
                    lineTo(w * 0.18f, h * 0.22f)
                    close()
                }
                drawPath(p, tint)
            }
            CrypIcon.PHOTOS, CrypIcon.IMAGE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.18f),
                    size = Size(w * 0.72f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.1f),
                    style = stroke
                )
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.35f, h * 0.38f))
                val m = Path().apply {
                    moveTo(w * 0.20f, h * 0.72f)
                    lineTo(w * 0.42f, h * 0.52f)
                    lineTo(w * 0.56f, h * 0.64f)
                    lineTo(w * 0.68f, h * 0.48f)
                    lineTo(w * 0.80f, h * 0.72f)
                }
                drawPath(m, tint, style = stroke)
            }
            CrypIcon.VIDEOS, CrypIcon.VIDEO -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.22f),
                    size = Size(w * 0.76f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.12f),
                    style = stroke
                )
                val play = Path().apply {
                    moveTo(w * 0.42f, h * 0.36f)
                    lineTo(w * 0.66f, h * 0.50f)
                    lineTo(w * 0.42f, h * 0.64f)
                    close()
                }
                drawPath(play, tint)
            }
            CrypIcon.AUDIO -> {
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.34f, h * 0.70f), style = stroke)
                drawCircle(tint, radius = w * 0.11f, center = Offset(w * 0.68f, h * 0.62f), style = stroke)
                val p = Path().apply {
                    moveTo(w * 0.45f, h * 0.70f)
                    lineTo(w * 0.45f, h * 0.26f)
                    lineTo(w * 0.79f, h * 0.18f)
                    lineTo(w * 0.79f, h * 0.62f)
                }
                drawPath(p, tint, style = stroke)
            }
            CrypIcon.PDF, CrypIcon.DOC, CrypIcon.FILE -> {
                val p = Path().apply {
                    moveTo(w * 0.24f, h * 0.14f)
                    lineTo(w * 0.62f, h * 0.14f)
                    lineTo(w * 0.78f, h * 0.30f)
                    lineTo(w * 0.78f, h * 0.86f)
                    lineTo(w * 0.24f, h * 0.86f)
                    close()
                }
                drawPath(p, tint, style = stroke)
                drawLine(tint, Offset(w * 0.36f, h * 0.48f), Offset(w * 0.66f, h * 0.48f), strokeWidth = sw)
                drawLine(tint, Offset(w * 0.36f, h * 0.64f), Offset(w * 0.66f, h * 0.64f), strokeWidth = sw)
                if (icon == CrypIcon.PDF) {
                    drawLine(tint, Offset(w * 0.36f, h * 0.34f), Offset(w * 0.54f, h * 0.34f), strokeWidth = sw)
                }
            }
            CrypIcon.ARCHIVE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.64f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.08f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.18f, h * 0.38f), Offset(w * 0.82f, h * 0.38f), strokeWidth = sw)
                drawLine(tint, Offset(w * 0.50f, h * 0.38f), Offset(w * 0.50f, h * 0.70f), strokeWidth = sw)
            }
            CrypIcon.RECENT -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawLine(tint, Offset(w * 0.5f, h * 0.28f), Offset(w * 0.5f, h * 0.52f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.5f, h * 0.52f), Offset(w * 0.66f, h * 0.60f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.STARRED -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.61f, h * 0.38f)
                    lineTo(w * 0.86f, h * 0.40f)
                    lineTo(w * 0.67f, h * 0.58f)
                    lineTo(w * 0.72f, h * 0.84f)
                    lineTo(w * 0.50f, h * 0.70f)
                    lineTo(w * 0.28f, h * 0.84f)
                    lineTo(w * 0.33f, h * 0.58f)
                    lineTo(w * 0.14f, h * 0.40f)
                    lineTo(w * 0.39f, h * 0.38f)
                    close()
                }
                drawPath(p, tint, style = stroke)
            }
            CrypIcon.TRASH -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.28f), Offset(w * 0.82f, h * 0.28f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.38f, h * 0.18f), Offset(w * 0.62f, h * 0.18f), strokeWidth = sw, cap = StrokeCap.Round)
                val body = Path().apply {
                    moveTo(w * 0.26f, h * 0.28f)
                    lineTo(w * 0.30f, h * 0.82f)
                    lineTo(w * 0.70f, h * 0.82f)
                    lineTo(w * 0.74f, h * 0.28f)
                }
                drawPath(body, tint, style = stroke)
                drawLine(tint, Offset(w * 0.42f, h * 0.42f), Offset(w * 0.42f, h * 0.68f), strokeWidth = sw)
                drawLine(tint, Offset(w * 0.58f, h * 0.42f), Offset(w * 0.58f, h * 0.68f), strokeWidth = sw)
            }
            CrypIcon.TRANSFERS -> {
                drawLine(tint, Offset(w * 0.34f, h * 0.78f), Offset(w * 0.34f, h * 0.24f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.20f, h * 0.38f), Offset(w * 0.34f, h * 0.22f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.48f, h * 0.38f), Offset(w * 0.34f, h * 0.22f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.68f, h * 0.22f), Offset(w * 0.68f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.54f, h * 0.62f), Offset(w * 0.68f, h * 0.78f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.82f, h * 0.62f), Offset(w * 0.68f, h * 0.78f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.SEARCH -> {
                drawCircle(tint, radius = w * 0.26f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(tint, Offset(w * 0.64f, h * 0.64f), Offset(w * 0.84f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.UPLOAD -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.68f), Offset(w * 0.5f, h * 0.20f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.30f, h * 0.40f), Offset(w * 0.5f, h * 0.20f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.70f, h * 0.40f), Offset(w * 0.5f, h * 0.20f), strokeWidth = sw, cap = StrokeCap.Round)
                val tray = Path().apply {
                    moveTo(w * 0.18f, h * 0.62f)
                    lineTo(w * 0.18f, h * 0.82f)
                    lineTo(w * 0.82f, h * 0.82f)
                    lineTo(w * 0.82f, h * 0.62f)
                }
                drawPath(tray, tint, style = stroke)
            }
            CrypIcon.GRID -> {
                val r = CornerRadius(w * 0.06f)
                val s = Size(w * 0.28f, h * 0.28f)
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.16f), s, r, style = stroke)
                drawRoundRect(tint, Offset(w * 0.56f, h * 0.16f), s, r, style = stroke)
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.56f), s, r, style = stroke)
                drawRoundRect(tint, Offset(w * 0.56f, h * 0.56f), s, r, style = stroke)
            }
            CrypIcon.LIST -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.28f), Offset(w * 0.82f, h * 0.28f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.18f, h * 0.50f), Offset(w * 0.82f, h * 0.50f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.18f, h * 0.72f), Offset(w * 0.82f, h * 0.72f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.SYNC -> {
                val cx = w * 0.5f
                val cy = h * 0.5f
                val r = w * 0.31f
                val arcTopLeft = Offset(cx - r, cy - r)
                val arcSize = Size(r * 2f, r * 2f)
                // Clean symmetrical two-arc refresh glyph with tangent arrowheads
                drawArc(
                    color = tint,
                    startAngle = 210f,
                    sweepAngle = 125f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = 30f,
                    sweepAngle = 125f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = stroke
                )
                // Top-right arrowhead (end of top arc at 335 deg)
                val trX = cx + r * kotlin.math.cos(Math.toRadians(335.0)).toFloat()
                val trY = cy + r * kotlin.math.sin(Math.toRadians(335.0)).toFloat()
                val topHead = Path().apply {
                    moveTo(trX, trY + h * 0.03f)
                    lineTo(trX + w * 0.08f, trY - h * 0.14f)
                    lineTo(trX - w * 0.11f, trY - h * 0.02f)
                    close()
                }
                drawPath(topHead, tint)
                // Bottom-left arrowhead (end of bottom arc at 155 deg)
                val blX = cx + r * kotlin.math.cos(Math.toRadians(155.0)).toFloat()
                val blY = cy + r * kotlin.math.sin(Math.toRadians(155.0)).toFloat()
                val botHead = Path().apply {
                    moveTo(blX, blY - h * 0.03f)
                    lineTo(blX - w * 0.08f, blY + h * 0.14f)
                    lineTo(blX + w * 0.11f, blY + h * 0.02f)
                    close()
                }
                drawPath(botHead, tint)
            }
            CrypIcon.INFO -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.5f, h * 0.33f))
                drawLine(tint, Offset(w * 0.5f, h * 0.45f), Offset(w * 0.5f, h * 0.69f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.FOLDER_OPEN -> {
                val p = Path().apply {
                    moveTo(w * 0.14f, h * 0.30f)
                    lineTo(w * 0.40f, h * 0.30f)
                    lineTo(w * 0.48f, h * 0.40f)
                    lineTo(w * 0.84f, h * 0.40f)
                    lineTo(w * 0.84f, h * 0.52f)
                    moveTo(w * 0.14f, h * 0.30f)
                    lineTo(w * 0.14f, h * 0.78f)
                    lineTo(w * 0.78f, h * 0.78f)
                    lineTo(w * 0.88f, h * 0.50f)
                    lineTo(w * 0.28f, h * 0.50f)
                    lineTo(w * 0.14f, h * 0.78f)
                }
                drawPath(p, tint, style = stroke)
            }
            CrypIcon.HELP -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawArc(
                    color = tint,
                    startAngle = 190f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.38f, h * 0.28f),
                    size = Size(w * 0.24f, h * 0.20f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.52f, h * 0.48f), Offset(w * 0.50f, h * 0.56f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.50f, h * 0.68f))
            }
            CrypIcon.BACK -> {
                drawLine(tint, Offset(w * 0.76f, h * 0.5f), Offset(w * 0.24f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.46f, h * 0.28f), Offset(w * 0.24f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.46f, h * 0.72f), Offset(w * 0.24f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.FORWARD -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.5f), Offset(w * 0.76f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.54f, h * 0.28f), Offset(w * 0.76f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.54f, h * 0.72f), Offset(w * 0.76f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.CLOSE -> {
                drawLine(tint, Offset(w * 0.26f, h * 0.26f), Offset(w * 0.74f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.74f, h * 0.26f), Offset(w * 0.26f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            CrypIcon.LOCK -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.22f, h * 0.46f),
                    size = Size(w * 0.56f, h * 0.38f),
                    cornerRadius = CornerRadius(w * 0.08f),
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.32f, h * 0.18f),
                    size = Size(w * 0.36f, h * 0.42f),
                    style = stroke
                )
            }
            CrypIcon.SETTINGS -> {
                val cx = w * 0.5f
                val cy = h * 0.5f
                drawCircle(tint, radius = w * 0.13f, center = Offset(cx, cy), style = stroke)
                drawCircle(tint, radius = w * 0.27f, center = Offset(cx, cy), style = stroke)
                for (i in 0 until 8) {
                    val angle = Math.toRadians(i * 45.0)
                    val x1 = cx + w * 0.27f * kotlin.math.cos(angle).toFloat()
                    val y1 = cy + h * 0.27f * kotlin.math.sin(angle).toFloat()
                    val x2 = cx + w * 0.38f * kotlin.math.cos(angle).toFloat()
                    val y2 = cy + h * 0.38f * kotlin.math.sin(angle).toFloat()
                    drawLine(tint, Offset(x1, y1), Offset(x2, y2), strokeWidth = sw * 1.35f, cap = StrokeCap.Round)
                }
            }
            CrypIcon.QR -> {
                val r = CornerRadius(w * 0.04f)
                val s = Size(w * 0.28f, h * 0.28f)
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.16f), s, r, style = stroke)
                drawRoundRect(tint, Offset(w * 0.56f, h * 0.16f), s, r, style = stroke)
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.56f), s, r, style = stroke)
                drawRect(tint, Offset(w * 0.58f, h * 0.58f), Size(w * 0.12f, h * 0.12f))
                drawRect(tint, Offset(w * 0.74f, h * 0.74f), Size(w * 0.10f, h * 0.10f))
            }
        }
    }
}

private data class NodeBadgeStyle(val icon: CrypIcon, val bg: Color, val fg: Color)

private fun nodeBadgeStyle(node: Nodes): NodeBadgeStyle {
    val mime = node.mime?.lowercase().orEmpty()
    val ext = node.name.substringAfterLast('.', "").lowercase()
    return when {
        node.type == "folder" -> NodeBadgeStyle(CrypIcon.FOLDER, Color(0xFFDBEAFE), Color(0xFF2563EB))
        mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg") ->
            NodeBadgeStyle(CrypIcon.IMAGE, Color(0xFFDCFCE7), Color(0xFF15803D))
        mime.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "m4v", "3gp") ->
            NodeBadgeStyle(CrypIcon.VIDEO, Color(0xFFF3E8FF), Color(0xFF7E22CE))
        mime.startsWith("audio/") || ext in setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus") ->
            NodeBadgeStyle(CrypIcon.AUDIO, Color(0xFFFEF3C7), Color(0xFFB45309))
        mime == "application/pdf" || ext == "pdf" ->
            NodeBadgeStyle(CrypIcon.PDF, Color(0xFFFEE2E2), Color(0xFFDC2626))
        ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso") ->
            NodeBadgeStyle(CrypIcon.ARCHIVE, Color(0xFFFFEDD5), Color(0xFFC2410C))
        isTextPreviewable(node) || ext in setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "rtf", "odt") ->
            NodeBadgeStyle(CrypIcon.DOC, Color(0xFFE0F2FE), Color(0xFF0369A1))
        else -> NodeBadgeStyle(CrypIcon.FILE, Color(0xFFF1F5F9), Color(0xFF475569))
    }
}

@Composable
fun NodeTypeIconTile(node: Nodes, tileSize: Dp = 36.dp, iconSize: Dp = 20.dp) {
    val style = nodeBadgeStyle(node)
    Box(
        modifier = Modifier
            .size(tileSize)
            .background(style.bg, RoundedCornerShape(9.dp)),
        contentAlignment = Alignment.Center
    ) {
        DesktopVectorIcon(icon = style.icon, tint = style.fg, size = iconSize)
    }
}
