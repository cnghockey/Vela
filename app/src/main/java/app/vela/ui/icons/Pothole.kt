package app.vela.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** A wheel in a hole in the road. Material Symbols has no pothole, so this one is drawn here, on
 *  the grid [Sym] uses and in its weight. */
val Pothole: ImageVector by lazy {
    val ink = SolidColor(Color.Black)
    ImageVector.Builder(name = "Pothole", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 960f, viewportHeight = 960f)
        .addPath(
            addPathNodes("M80,560H215Q250,560 262,594L300,700Q340,820 480,820Q620,820 660,700L698,594Q710,560 745,560H880"),
            stroke = ink, strokeLineWidth = 80f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
        .addPath(addPathNodes("M290,440a190,190 0,1 0,380 0a190,190 0,1 0,-380 0Z"), stroke = ink, strokeLineWidth = 90f)
        .addPath(addPathNodes("M430,440a50,50 0,1 0,100 0a50,50 0,1 0,-100 0Z"), fill = ink)
        .build()
}
