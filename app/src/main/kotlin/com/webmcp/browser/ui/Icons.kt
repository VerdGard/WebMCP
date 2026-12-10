package com.webmcp.browser.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Icon set for the toolbar and panels.
 *
 * Hand-built vector paths rather than `material-icons-extended`: that artifact is
 * deprecated for new code and ships thousands of unused icons. Every glyph is a
 * 24x24 stroke path, so it renders crisply at any density and inherits tint.
 */
object WebMcpIcons {

    private fun build(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    /**
     * Stroke-style glyph: one path, round caps, width 2. Callers tint with
     * `Icon(imageVector = ..., tint = ...)`.
     */
    private fun strokeIcon(name: String, fill: Boolean = false, d: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        build(name) {
            path(
                fill = if (fill) SolidColor(Color(0xFF000000)) else null,
                stroke = if (fill) null else SolidColor(Color(0xFF000000)),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = d,
            )
        }

    /**
     * Full circle from two half-arcs. `arcTo` alone cannot close a circle, and a
     * degenerate arc renders nothing, which is why this helper exists.
     */
    private fun androidx.compose.ui.graphics.vector.PathBuilder.circle(
        cx: Float,
        cy: Float,
        r: Float,
    ) {
        moveTo(cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = cx, y1 = cy - r)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = cx + r, y1 = cy)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = cx, y1 = cy + r)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = cx - r, y1 = cy)
        close()
    }

    /** A filled dot for the overflow glyph. */
    private fun androidx.compose.ui.graphics.vector.PathBuilder.dot(cx: Float, cy: Float) {
        circle(cx, cy, 1.6f)
    }

    // ---------------------------------------------------------------- navigation

    val ArrowBack: ImageVector = strokeIcon("ArrowBack") {
        moveTo(20f, 12f)
        horizontalLineTo(4f)
        moveTo(10f, 6f)
        lineTo(4f, 12f)
        lineTo(10f, 18f)
    }

    val ArrowForward: ImageVector = strokeIcon("ArrowForward") {
        moveTo(4f, 12f)
        horizontalLineTo(20f)
        moveTo(14f, 6f)
        lineTo(20f, 12f)
        lineTo(14f, 18f)
    }

    val Reload: ImageVector = strokeIcon("Reload") {
        // Three-quarter arc with an arrowhead, the standard refresh glyph.
        moveTo(20f, 12f)
        arcTo(8f, 8f, 0f, true, true, 12f, 4f)
        moveTo(12f, 4f)
        lineTo(16f, 4f)
        moveTo(12f, 4f)
        lineTo(12f, 8f)
    }

    val Stop: ImageVector = strokeIcon("Stop") {
        moveTo(6f, 6f)
        lineTo(18f, 18f)
        moveTo(18f, 6f)
        lineTo(6f, 18f)
    }

    val Home: ImageVector = strokeIcon("Home") {
        moveTo(3f, 11f)
        lineTo(12f, 3f)
        lineTo(21f, 11f)
        moveTo(5.5f, 9.5f)
        verticalLineTo(20f)
        horizontalLineTo(18.5f)
        verticalLineTo(9.5f)
        moveTo(10f, 20f)
        verticalLineTo(14f)
        horizontalLineTo(14f)
        verticalLineTo(20f)
    }

    // -------------------------------------------------------------------- chrome

    val Tabs: ImageVector = strokeIcon("Tabs") {
        moveTo(8f, 4f)
        horizontalLineTo(20f)
        verticalLineTo(16f)
        moveTo(4f, 8f)
        verticalLineTo(20f)
        horizontalLineTo(16f)
    }

    val Plus: ImageVector = strokeIcon("Plus") {
        moveTo(12f, 5f)
        verticalLineTo(19f)
        moveTo(5f, 12f)
        horizontalLineTo(19f)
    }

    val Close: ImageVector = strokeIcon("Close") {
        moveTo(7f, 7f)
        lineTo(17f, 17f)
        moveTo(17f, 7f)
        lineTo(7f, 17f)
    }

    val Menu: ImageVector = strokeIcon("Menu") {
        moveTo(4f, 7f)
        horizontalLineTo(20f)
        moveTo(4f, 12f)
        horizontalLineTo(20f)
        moveTo(4f, 17f)
        horizontalLineTo(20f)
    }

    val MoreVert: ImageVector = build("MoreVert") {
        path(fill = SolidColor(Color(0xFF000000))) {
            dot(12f, 6f)
            dot(12f, 12f)
            dot(12f, 18f)
        }
    }

    val Search: ImageVector = strokeIcon("Search") {
        circle(10.5f, 10.5f, 6.5f)
        moveTo(15.4f, 15.4f)
        lineTo(20f, 20f)
    }

    val Globe: ImageVector = strokeIcon("Globe") {
        circle(12f, 12f, 9f)
        moveTo(3f, 12f)
        horizontalLineTo(21f)
        moveTo(12f, 3f)
        cubicTo(15f, 6.5f, 15f, 17.5f, 12f, 21f)
        moveTo(12f, 3f)
        cubicTo(9f, 6.5f, 9f, 17.5f, 12f, 21f)
    }

    val Lock: ImageVector = strokeIcon("Lock") {
        moveTo(6f, 11f)
        horizontalLineTo(18f)
        verticalLineTo(20f)
        horizontalLineTo(6f)
        close()
        moveTo(8.5f, 11f)
        verticalLineTo(8f)
        arcTo(3.5f, 3.5f, 0f, true, true, 15.5f, 8f)
        verticalLineTo(11f)
    }

    // -------------------------------------------------------------------- actions

    val Star: ImageVector = strokeIcon("Star") {
        moveTo(12f, 4f)
        lineTo(14.4f, 9.2f)
        lineTo(20f, 10f)
        lineTo(16f, 14f)
        lineTo(17f, 20f)
        lineTo(12f, 17.3f)
        lineTo(7f, 20f)
        lineTo(8f, 14f)
        lineTo(4f, 10f)
        lineTo(9.6f, 9.2f)
        close()
    }

    val StarFilled: ImageVector = build("StarFilled") {
        path(fill = SolidColor(Color(0xFF000000))) {
            moveTo(12f, 3.6f)
            lineTo(14.6f, 9.2f)
            lineTo(20.6f, 10f)
            lineTo(16.2f, 14.3f)
            lineTo(17.3f, 20.4f)
            lineTo(12f, 17.5f)
            lineTo(6.7f, 20.4f)
            lineTo(7.8f, 14.3f)
            lineTo(3.4f, 10f)
            lineTo(9.4f, 9.2f)
            close()
        }
    }

    val History: ImageVector = strokeIcon("History") {
        // Clock face with a counter-clockwise arrow tail.
        circle(12f, 12f, 8f)
        moveTo(12f, 7.5f)
        verticalLineTo(12f)
        lineTo(15f, 14f)
        moveTo(4f, 12f)
        lineTo(1.6f, 9.8f)
        moveTo(4f, 12f)
        lineTo(6.4f, 9.8f)
    }

    val Download: ImageVector = strokeIcon("Download") {
        moveTo(12f, 4f)
        verticalLineTo(15f)
        moveTo(7.5f, 10.5f)
        lineTo(12f, 15f)
        lineTo(16.5f, 10.5f)
        moveTo(5f, 19f)
        horizontalLineTo(19f)
    }

    val Share: ImageVector = strokeIcon("Share") {
        moveTo(8.2f, 10.7f)
        lineTo(15.8f, 14.8f)
        moveTo(15.8f, 8.6f)
        lineTo(8.2f, 12.7f)
        circle(18f, 5.5f, 2.4f)
        circle(6f, 12f, 2.4f)
        circle(18f, 18.5f, 2.4f)
    }

    val Code: ImageVector = strokeIcon("Code") {
        moveTo(9f, 8f)
        lineTo(5f, 12f)
        lineTo(9f, 16f)
        moveTo(15f, 8f)
        lineTo(19f, 12f)
        lineTo(15f, 16f)
    }

    val Desktop: ImageVector = strokeIcon("Desktop") {
        moveTo(3f, 5f)
        horizontalLineTo(21f)
        verticalLineTo(16f)
        horizontalLineTo(3f)
        close()
        moveTo(9f, 20f)
        horizontalLineTo(15f)
        moveTo(12f, 16f)
        verticalLineTo(20f)
    }

    val Moon: ImageVector = strokeIcon("Moon") {
        moveTo(20f, 14.5f)
        arcTo(8.5f, 8.5f, 0f, true, true, 9.5f, 4f)
        arcTo(6.8f, 6.8f, 0f, false, false, 20f, 14.5f)
        close()
    }

    val Shield: ImageVector = strokeIcon("Shield") {
        moveTo(12f, 3.5f)
        lineTo(19f, 6.5f)
        verticalLineTo(12f)
        cubicTo(19f, 16.2f, 15.8f, 19.4f, 12f, 20.5f)
        cubicTo(8.2f, 19.4f, 5f, 16.2f, 5f, 12f)
        verticalLineTo(6.5f)
        close()
        moveTo(8.8f, 12.2f)
        lineTo(11.2f, 14.6f)
        lineTo(15.4f, 9.8f)
    }

    val Tune: ImageVector = strokeIcon("Tune") {
        moveTo(4f, 8f)
        horizontalLineTo(20f)
        moveTo(4f, 16f)
        horizontalLineTo(20f)
        moveTo(9f, 5.5f)
        verticalLineTo(10.5f)
        moveTo(15f, 13.5f)
        verticalLineTo(18.5f)
    }

    val Info: ImageVector = strokeIcon("Info") {
        circle(12f, 12f, 8.5f)
        moveTo(12f, 11f)
        verticalLineTo(16.5f)
        moveTo(12f, 8f)
        lineTo(12f, 8.4f)
    }

    val Server: ImageVector = strokeIcon("Server") {
        moveTo(4f, 5f)
        horizontalLineTo(20f)
        verticalLineTo(10f)
        horizontalLineTo(4f)
        close()
        moveTo(4f, 14f)
        horizontalLineTo(20f)
        verticalLineTo(19f)
        horizontalLineTo(4f)
        close()
        moveTo(7.5f, 7.5f)
        lineTo(7.5f, 7.6f)
        moveTo(7.5f, 16.5f)
        lineTo(7.5f, 16.6f)
    }

    val Bolt: ImageVector = strokeIcon("Bolt") {
        moveTo(13f, 3f)
        lineTo(6f, 13.5f)
        horizontalLineTo(11.5f)
        lineTo(11f, 21f)
        lineTo(18f, 10.5f)
        horizontalLineTo(12.5f)
        close()
    }

    val Bookmark: ImageVector = strokeIcon("Bookmark") {
        moveTo(7f, 4f)
        horizontalLineTo(17f)
        verticalLineTo(20f)
        lineTo(12f, 16f)
        lineTo(7f, 20f)
        close()
    }

    val Reader: ImageVector = strokeIcon("Reader") {
        moveTo(4f, 6f)
        horizontalLineTo(20f)
        moveTo(4f, 11f)
        horizontalLineTo(20f)
        moveTo(4f, 16f)
        horizontalLineTo(14f)
    }
}
