package com.docworkspace.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * One hand-drawn line-icon set for the whole app. Every glyph is drawn on a
 * 24×24 grid with a single stroke weight, so the navigation, lists and empty
 * states share the same visual rhythm instead of mixing emoji and text labels.
 */
enum class DocIconKind {
    Folder,
    Document,
    Sync,
    Alert,
    Storage,
    Settings,
    Adjust,
    Check,
    Back,
    Cloud,
    Trash,
    More,
    Close,
    Chevron,
    Shield,
    Search,
    Undo,
    Redo,
    Pdf,
    Image,
    Code,
    Scan,
    Key,
    Plus,
    Home,
    Review,
    MediaAudio,
    MediaVideo,
    MediaPlay,
    MediaPause,
    GridView,
    ListView,
    Pen,
    Copy,
    Download,
    Move,
}

/** The document glyph that matches the format family. */
fun fileIcon(capability: String): DocIconKind = when (capability) {
    "pdf" -> DocIconKind.Pdf
    "image" -> DocIconKind.Image
    "audio" -> DocIconKind.MediaAudio
    "video" -> DocIconKind.MediaVideo
    "json", "xml" -> DocIconKind.Code
    else -> DocIconKind.Document
}

@Composable
fun DocIcon(
    kind: DocIconKind,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    strokeWidth: Float = 1.7f,
) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val stroke = Stroke(
            width = strokeWidth * s,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        fun path(block: Path.() -> Unit): Path = Path().apply {
            block()
        }

        when (kind) {
            DocIconKind.Folder -> {
                val p = path {
                    moveTo(3f * s, 8f * s)
                    lineTo(3f * s, 19.5f * s)
                    lineTo(21f * s, 19.5f * s)
                    lineTo(21f * s, 8.5f * s)
                    lineTo(11f * s, 8.5f * s)
                    lineTo(9f * s, 5.5f * s)
                    lineTo(3f * s, 5.5f * s)
                    close()
                }
                drawPath(p, tint, style = stroke)
            }
            DocIconKind.GridView -> {
                val cells = listOf(
                    Pair(4f, 4f), Pair(13f, 4f), Pair(4f, 13f), Pair(13f, 13f),
                )
                for ((cx, cy) in cells) {
                    val p = path {
                        moveTo(cx * s, cy * s)
                        lineTo((cx + 7f) * s, cy * s)
                        lineTo((cx + 7f) * s, (cy + 7f) * s)
                        lineTo(cx * s, (cy + 7f) * s)
                        close()
                    }
                    drawPath(p, tint, style = stroke)
                }
            }
            DocIconKind.ListView -> {
                for (cy in listOf(6f, 12f, 18f)) {
                    val p = path {
                        moveTo(4f * s, cy * s)
                        lineTo(20f * s, cy * s)
                    }
                    drawPath(p, tint, style = stroke)
                }
            }

            DocIconKind.Document -> {
                val p = path {
                    moveTo(6f * s, 3.5f * s)
                    lineTo(14f * s, 3.5f * s)
                    lineTo(19f * s, 8.5f * s)
                    lineTo(19f * s, 20.5f * s)
                    lineTo(6f * s, 20.5f * s)
                    close()
                    moveTo(14f * s, 3.5f * s)
                    lineTo(14f * s, 8.5f * s)
                    lineTo(19f * s, 8.5f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Review -> {
                val page = path {
                    moveTo(6f * s, 3.5f * s)
                    lineTo(14f * s, 3.5f * s)
                    lineTo(19f * s, 8.5f * s)
                    lineTo(19f * s, 20.5f * s)
                    lineTo(6f * s, 20.5f * s)
                    close()
                    moveTo(14f * s, 3.5f * s)
                    lineTo(14f * s, 8.5f * s)
                    lineTo(19f * s, 8.5f * s)
                }
                drawPath(page, tint, style = stroke)
                val check = path {
                    moveTo(9f * s, 13.6f * s)
                    lineTo(11.4f * s, 16f * s)
                    lineTo(15.7f * s, 11.2f * s)
                }
                drawPath(check, tint, style = stroke)
            }

            DocIconKind.Home -> {
                val p = path {
                    moveTo(4f * s, 10.5f * s)
                    lineTo(12f * s, 4f * s)
                    lineTo(20f * s, 10.5f * s)
                    moveTo(6.2f * s, 10f * s)
                    lineTo(6.2f * s, 20f * s)
                    lineTo(17.8f * s, 20f * s)
                    lineTo(17.8f * s, 10f * s)
                    moveTo(9.8f * s, 20f * s)
                    lineTo(9.8f * s, 14.2f * s)
                    lineTo(14.2f * s, 14.2f * s)
                    lineTo(14.2f * s, 20f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Plus -> {
                val p = path {
                    moveTo(12f * s, 5f * s)
                    lineTo(12f * s, 19f * s)
                    moveTo(5f * s, 12f * s)
                    lineTo(19f * s, 12f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Sync -> {
                val p = path {
                    // Upper arc sweeping right, lower arc sweeping left.
                    moveTo(4f * s, 11f * s)
                    cubicTo(4.4f * s, 6.6f * s, 8.1f * s, 4.2f * s, 12f * s, 4.6f * s)
                    cubicTo(14.8f * s, 4.9f * s, 17.2f * s, 6.6f * s, 18.4f * s, 9f * s)
                    moveTo(18.4f * s, 9f * s)
                    lineTo(18.6f * s, 4.6f * s)
                    moveTo(18.4f * s, 9f * s)
                    lineTo(14.2f * s, 8.2f * s)
                    // Lower half.
                    moveTo(20f * s, 13f * s)
                    cubicTo(19.6f * s, 17.4f * s, 15.9f * s, 19.8f * s, 12f * s, 19.4f * s)
                    cubicTo(9.2f * s, 19.1f * s, 6.8f * s, 17.4f * s, 5.6f * s, 15f * s)
                    moveTo(5.6f * s, 15f * s)
                    lineTo(5.4f * s, 19.4f * s)
                    moveTo(5.6f * s, 15f * s)
                    lineTo(9.8f * s, 15.8f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Alert -> {
                val p = path {
                    moveTo(12f * s, 3.6f * s)
                    lineTo(21.2f * s, 20.2f * s)
                    lineTo(2.8f * s, 20.2f * s)
                    close()
                    moveTo(12f * s, 9.4f * s)
                    lineTo(12f * s, 14.2f * s)
                }
                drawPath(p, tint, style = stroke)
                drawCircle(tint, radius = 1.05f * s, center = Offset(12f * s, 17.2f * s))
            }

            DocIconKind.Storage -> {
                val p = path {
                    moveTo(4.4f * s, 7.2f * s)
                    lineTo(19.6f * s, 7.2f * s)
                    moveTo(4.4f * s, 12.4f * s)
                    lineTo(19.6f * s, 12.4f * s)
                    moveTo(4.4f * s, 17.6f * s)
                    lineTo(19.6f * s, 17.6f * s)
                }
                drawPath(p, tint, style = stroke)
                drawCircle(tint, radius = 1.1f * s, center = Offset(8f * s, 7.2f * s))
                drawCircle(tint, radius = 1.1f * s, center = Offset(8f * s, 12.4f * s))
                drawCircle(tint, radius = 1.1f * s, center = Offset(8f * s, 17.6f * s))
            }

            DocIconKind.Settings, DocIconKind.Adjust -> {
                // Sliders, not a sun-like gear: the destination is for adjusting
                // this phone's connection, sync and storage behaviour.
                val rows = listOf(7f to 9f, 12f to 15.4f, 17f to 7.2f)
                rows.forEach { (y, knobX) ->
                    // Break the rail around the knob instead of painting over
                    // it with whatever background this icon happens to sit on.
                    drawLine(
                        color = tint,
                        start = Offset(4.6f * s, y * s),
                        end = Offset((knobX - 2.8f) * s, y * s),
                        strokeWidth = stroke.width,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = tint,
                        start = Offset((knobX + 2.8f) * s, y * s),
                        end = Offset(19.4f * s, y * s),
                        strokeWidth = stroke.width,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        color = tint,
                        radius = 2.15f * s,
                        center = Offset(knobX * s, y * s),
                        style = stroke,
                    )
                }
            }

            DocIconKind.Check -> {
                val p = path {
                    moveTo(4.5f * s, 12.6f * s)
                    lineTo(9.6f * s, 17.6f * s)
                    lineTo(19.5f * s, 6.6f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Back -> {
                val p = path {
                    moveTo(14.5f * s, 5f * s)
                    lineTo(7.5f * s, 12f * s)
                    lineTo(14.5f * s, 19f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Cloud -> {
                val p = path {
                    moveTo(7f * s, 18f * s)
                    cubicTo(4.2f * s, 18f * s, 2.6f * s, 15.6f * s, 3.2f * s, 13.2f * s)
                    cubicTo(3.7f * s, 11.2f * s, 5.4f * s, 10.1f * s, 7.2f * s, 10.3f * s)
                    cubicTo(7.8f * s, 7.4f * s, 10.2f * s, 5.4f * s, 13.2f * s, 5.6f * s)
                    cubicTo(16f * s, 5.8f * s, 18.3f * s, 7.8f * s, 18.6f * s, 10.4f * s)
                    cubicTo(20.8f * s, 10.7f * s, 22f * s, 12.6f * s, 21.5f * s, 14.8f * s)
                    cubicTo(21.1f * s, 16.8f * s, 19.2f * s, 18f * s, 17.2f * s, 18f * s)
                }
                drawPath(p, tint, style = stroke)
                val tail = path {
                    moveTo(12f * s, 12.6f * s)
                    lineTo(12f * s, 20.4f * s)
                    moveTo(9.4f * s, 17.8f * s)
                    lineTo(12f * s, 20.4f * s)
                    lineTo(14.6f * s, 17.8f * s)
                }
                drawPath(tail, tint, style = stroke)
            }

            DocIconKind.Close -> {
                val p = path {
                    moveTo(6.4f * s, 6.4f * s)
                    lineTo(17.6f * s, 17.6f * s)
                    moveTo(17.6f * s, 6.4f * s)
                    lineTo(6.4f * s, 17.6f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Chevron -> {
                val p = path {
                    moveTo(9.4f * s, 5.4f * s)
                    lineTo(16f * s, 12f * s)
                    lineTo(9.4f * s, 18.6f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Shield -> {
                val p = path {
                    moveTo(12f * s, 3.4f * s)
                    lineTo(19.4f * s, 6.2f * s)
                    lineTo(19.4f * s, 12f * s)
                    cubicTo(19.4f * s, 16.4f * s, 16.2f * s, 19.4f * s, 12f * s, 20.8f * s)
                    cubicTo(7.8f * s, 19.4f * s, 4.6f * s, 16.4f * s, 4.6f * s, 12f * s)
                    lineTo(4.6f * s, 6.2f * s)
                    close()
                    moveTo(8.8f * s, 12f * s)
                    lineTo(11.2f * s, 14.4f * s)
                    lineTo(15.4f * s, 9.8f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Search -> {
                drawCircle(tint, radius = 5.6f * s, center = Offset(10.4f * s, 10.4f * s), style = stroke)
                drawLine(
                    tint,
                    start = Offset(14.6f * s, 14.6f * s),
                    end = Offset(19.6f * s, 19.6f * s),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            DocIconKind.Pdf -> {
                val p = path {
                    moveTo(6f * s, 3.5f * s)
                    lineTo(14f * s, 3.5f * s)
                    lineTo(19f * s, 8.5f * s)
                    lineTo(19f * s, 20.5f * s)
                    lineTo(6f * s, 20.5f * s)
                    close()
                    moveTo(14f * s, 3.5f * s)
                    lineTo(14f * s, 8.5f * s)
                    lineTo(19f * s, 8.5f * s)
                }
                drawPath(p, tint, style = stroke)
                // A ruled band reads as a document page, distinct from the plain sheet.
                drawLine(
                    tint,
                    start = Offset(9f * s, 13.2f * s),
                    end = Offset(16f * s, 13.2f * s),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    tint,
                    start = Offset(9f * s, 16.6f * s),
                    end = Offset(13.6f * s, 16.6f * s),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            DocIconKind.Image -> {
                val frame = path {
                    moveTo(4.2f * s, 5.4f * s)
                    lineTo(19.8f * s, 5.4f * s)
                    lineTo(19.8f * s, 18.6f * s)
                    lineTo(4.2f * s, 18.6f * s)
                    close()
                }
                drawPath(frame, tint, style = stroke)
                drawCircle(tint, radius = 1.55f * s, center = Offset(9f * s, 10f * s))
                val hills = path {
                    moveTo(4.6f * s, 17.2f * s)
                    lineTo(10.2f * s, 12.4f * s)
                    lineTo(13.8f * s, 15.6f * s)
                    lineTo(15.8f * s, 13.8f * s)
                    lineTo(19.4f * s, 17.2f * s)
                }
                drawPath(hills, tint, style = stroke)
            }

            DocIconKind.Code -> {
                val p = path {
                    moveTo(9f * s, 8.2f * s)
                    lineTo(5.2f * s, 12f * s)
                    lineTo(9f * s, 15.8f * s)
                    moveTo(15f * s, 8.2f * s)
                    lineTo(18.8f * s, 12f * s)
                    lineTo(15f * s, 15.8f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Scan -> {
                // Four corner brackets around a scan line: the act of reading a
                // code, not a generic camera.
                val p = path {
                    moveTo(4f * s, 9.2f * s)
                    lineTo(4f * s, 5.4f * s)
                    lineTo(7.8f * s, 5.4f * s)
                    moveTo(16.2f * s, 5.4f * s)
                    lineTo(20f * s, 5.4f * s)
                    lineTo(20f * s, 9.2f * s)
                    moveTo(20f * s, 14.8f * s)
                    lineTo(20f * s, 18.6f * s)
                    lineTo(16.2f * s, 18.6f * s)
                    moveTo(7.8f * s, 18.6f * s)
                    lineTo(4f * s, 18.6f * s)
                    lineTo(4f * s, 14.8f * s)
                }
                drawPath(p, tint, style = stroke)
                drawLine(
                    tint,
                    start = Offset(5f * s, 12f * s),
                    end = Offset(19f * s, 12f * s),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            DocIconKind.Key -> {
                drawCircle(tint, radius = 3.5f * s, center = Offset(8.4f * s, 12f * s), style = stroke)
                val p = path {
                    moveTo(11.9f * s, 12f * s)
                    lineTo(20.4f * s, 12f * s)
                    moveTo(17.4f * s, 12f * s)
                    lineTo(17.4f * s, 15.2f * s)
                    moveTo(20.4f * s, 12f * s)
                    lineTo(20.4f * s, 15f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Undo -> {
                val p = path {
                    moveTo(9.2f * s, 7.4f * s)
                    lineTo(4.6f * s, 12f * s)
                    lineTo(9.2f * s, 16.6f * s)
                    moveTo(4.6f * s, 12f * s)
                    lineTo(12.6f * s, 12f * s)
                    cubicTo(16.8f * s, 12f * s, 19.4f * s, 14.4f * s, 19.4f * s, 18.4f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Redo -> {
                val p = path {
                    moveTo(14.8f * s, 7.4f * s)
                    lineTo(19.4f * s, 12f * s)
                    lineTo(14.8f * s, 16.6f * s)
                    moveTo(19.4f * s, 12f * s)
                    lineTo(11.4f * s, 12f * s)
                    cubicTo(7.2f * s, 12f * s, 4.6f * s, 14.4f * s, 4.6f * s, 18.4f * s)
                }
                drawPath(p, tint, style = stroke)
            }


            DocIconKind.Pen -> {
                val body = path {
                    moveTo(4.5f * s, 19.5f * s)
                    lineTo(5.3f * s, 15.6f * s)
                    lineTo(15.4f * s, 5.5f * s)
                    lineTo(18.5f * s, 8.6f * s)
                    lineTo(8.4f * s, 18.7f * s)
                    close()
                    moveTo(14.2f * s, 6.7f * s)
                    lineTo(17.3f * s, 9.8f * s)
                }
                drawPath(body, tint, style = stroke)
            }

            DocIconKind.Copy -> {
                val back = path {
                    moveTo(8.5f * s, 8.5f * s)
                    lineTo(8.5f * s, 5.5f * s)
                    lineTo(19f * s, 5.5f * s)
                    lineTo(19f * s, 16f * s)
                    lineTo(16f * s, 16f * s)
                }
                val front = path {
                    moveTo(5f * s, 8.5f * s)
                    lineTo(15.5f * s, 8.5f * s)
                    lineTo(15.5f * s, 19f * s)
                    lineTo(5f * s, 19f * s)
                    close()
                }
                drawPath(back, tint, style = stroke)
                drawPath(front, tint, style = stroke)
            }

            DocIconKind.Download -> {
                val p = path {
                    moveTo(12f * s, 4.5f * s)
                    lineTo(12f * s, 15f * s)
                    moveTo(8.3f * s, 11.5f * s)
                    lineTo(12f * s, 15.2f * s)
                    lineTo(15.7f * s, 11.5f * s)
                    moveTo(5f * s, 18.8f * s)
                    lineTo(19f * s, 18.8f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.Move -> {
                val p = path {
                    moveTo(3.5f * s, 8f * s)
                    lineTo(3.5f * s, 19f * s)
                    lineTo(12f * s, 19f * s)
                    moveTo(3.5f * s, 8f * s)
                    lineTo(9f * s, 8f * s)
                    lineTo(11f * s, 10.5f * s)
                    lineTo(17f * s, 10.5f * s)
                    moveTo(15f * s, 13f * s)
                    lineTo(20.5f * s, 13f * s)
                    moveTo(18f * s, 10.8f * s)
                    lineTo(20.5f * s, 13f * s)
                    lineTo(18f * s, 15.2f * s)
                }
                drawPath(p, tint, style = stroke)
            }

            DocIconKind.MediaAudio -> {
                val stem = path {
                    moveTo(14.8f * s, 5.2f * s)
                    lineTo(14.8f * s, 15.8f * s)
                    moveTo(14.8f * s, 5.2f * s)
                    lineTo(19.2f * s, 7.2f * s)
                    lineTo(19.2f * s, 9.2f * s)
                }
                drawPath(stem, tint, style = stroke)
                drawCircle(tint, radius = 2.4f * s, center = Offset(12.3f * s, 16.2f * s), style = stroke)
            }

            DocIconKind.MediaVideo -> {
                val frame = path {
                    moveTo(4.2f * s, 6f * s)
                    lineTo(19.8f * s, 6f * s)
                    lineTo(19.8f * s, 18f * s)
                    lineTo(4.2f * s, 18f * s)
                    close()
                }
                drawPath(frame, tint, style = stroke)
                val play = path {
                    moveTo(10.2f * s, 9.2f * s)
                    lineTo(15.4f * s, 12f * s)
                    lineTo(10.2f * s, 14.8f * s)
                    close()
                }
                drawPath(play, tint, style = stroke)
            }

            DocIconKind.MediaPlay -> {
                val play = path {
                    moveTo(9.2f * s, 6.2f * s)
                    lineTo(18.2f * s, 12f * s)
                    lineTo(9.2f * s, 17.8f * s)
                    close()
                }
                drawPath(play, tint, style = stroke)
            }

            DocIconKind.MediaPause -> {
                val pause = path {
                    moveTo(9f * s, 6.4f * s)
                    lineTo(9f * s, 17.6f * s)
                    moveTo(15f * s, 6.4f * s)
                    lineTo(15f * s, 17.6f * s)
                }
                drawPath(pause, tint, style = stroke)
            }

            DocIconKind.More -> {
                drawCircle(tint, radius = 1.15f * s, center = Offset(6f * s, 12f * s))
                drawCircle(tint, radius = 1.15f * s, center = Offset(12f * s, 12f * s))
                drawCircle(tint, radius = 1.15f * s, center = Offset(18f * s, 12f * s))
            }

            DocIconKind.Trash -> {
                val p = path {
                    moveTo(4.5f * s, 7f * s)
                    lineTo(19.5f * s, 7f * s)
                    moveTo(9.5f * s, 7f * s)
                    lineTo(9.5f * s, 4.2f * s)
                    lineTo(14.5f * s, 4.2f * s)
                    lineTo(14.5f * s, 7f * s)
                    moveTo(6.4f * s, 7f * s)
                    lineTo(7.4f * s, 20.4f * s)
                    lineTo(16.6f * s, 20.4f * s)
                    lineTo(17.6f * s, 7f * s)
                    moveTo(10.4f * s, 10.8f * s)
                    lineTo(10.8f * s, 17f * s)
                    moveTo(13.6f * s, 10.8f * s)
                    lineTo(13.2f * s, 17f * s)
                }
                drawPath(p, tint, style = stroke)
            }
        }
    }
}

/**
 * File-type presentation: one quiet tinted tile per format family. The hues
 * are desaturated on purpose — paper-compatible tints, never candy — and the
 * tile is the only place type color appears, so rows stay calm while types
 * become scannable. Folders keep their own warm identity because a folder is
 * a place, not a format.
 */
enum class FileTypeFace(val lightBg: Long, val lightFg: Long, val darkBg: Long, val darkFg: Long) {
    FOLDER(0xFFF3E9D7, 0xFF8A6D3B, 0xFF2E2A1E, 0xFFD9BC7A),
    PDF(0xFFF9E8E4, 0xFF9C4038, 0xFF33201E, 0xFFE89A90),
    DOCUMENT(0xFFE9EFF5, 0xFF2F5D8A, 0xFF1E2A38, 0xFF9DC0E8),
    SPREADSHEET(0xFFE7F2EA, 0xFF3D7050, 0xFF1B2B22, 0xFF93D3AE),
    PRESENTATION(0xFFF8EEDF, 0xFF96620A, 0xFF2E2617, 0xFFE6C078),
    IMAGE(0xFFEDEAF5, 0xFF6B5580, 0xFF272230, 0xFFC4AEE0),
    MEDIA(0xFFE8F0F2, 0xFF3A6B75, 0xFF1A2A2D, 0xFF8FC7CF),
    CODE(0xFFECEAE4, 0xFF5C6470, 0xFF24272C, 0xFFAEB6C2),
    ARCHIVE(0xFFEFE9E4, 0xFF77593F, 0xFF2B241C, 0xFFC9A87F),
    OTHER(0xFFEFEDE6, 0xFF626B76, 0xFF22262B, 0xFF99A2AE),
}

fun fileTypeFace(name: String, capability: String, isDir: Boolean): FileTypeFace {
    if (isDir) return FileTypeFace.FOLDER
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        capability == "pdf" -> FileTypeFace.PDF
        capability == "image" -> FileTypeFace.IMAGE
        capability == "audio" || capability == "video" -> FileTypeFace.MEDIA
        capability == "json" || capability == "xml" -> FileTypeFace.CODE
        capability == "spreadsheet" -> FileTypeFace.SPREADSHEET
        capability == "presentation" -> FileTypeFace.PRESENTATION
        capability in setOf("word", "rtf", "text", "markdown") -> FileTypeFace.DOCUMENT
        capability == "archive" -> FileTypeFace.ARCHIVE
        ext in setOf("doc", "docx", "rtf", "odt", "txt", "md") -> FileTypeFace.DOCUMENT
        ext in setOf("xls", "xlsx", "csv", "ods") -> FileTypeFace.SPREADSHEET
        ext in setOf("ppt", "pptx", "odp", "key") -> FileTypeFace.PRESENTATION
        ext in setOf("zip", "rar", "7z", "tar", "gz") -> FileTypeFace.ARCHIVE
        ext in setOf("py", "js", "ts", "html", "css", "java", "kt", "rs", "c", "cpp", "h", "sh", "sql") -> FileTypeFace.CODE
        else -> FileTypeFace.OTHER
    }
}
