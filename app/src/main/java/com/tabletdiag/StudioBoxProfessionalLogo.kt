package com.tabletdiag

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun StudioBoxProfessionalLogo(modifier: Modifier = Modifier.size(40.dp)) {
    Canvas(modifier.semantics { contentDescription = "StudioBox" }) {
        val side = size.minDimension
        val ox = (size.width - side) / 2f
        val oy = (size.height - side) / 2f
        fun face(color: Color, vararg vertices: Pair<Float, Float>) {
            val path = Path().apply {
                moveTo(ox + vertices.first().first * side, oy + vertices.first().second * side)
                vertices.drop(1).forEach { (x, y) -> lineTo(ox + x * side, oy + y * side) }
                close()
            }
            drawPath(path, color)
        }
        face(Color(0xFF73B8FF), .5f to .04f, .94f to .28f, .5f to .52f, .06f to .28f)
        face(Color(0xFF3989FF), .06f to .32f, .48f to .55f, .48f to .96f, .06f to .73f)
        face(Color(0xFF1957B8), .52f to .55f, .94f to .32f, .94f to .73f, .52f to .96f)
    }
}
