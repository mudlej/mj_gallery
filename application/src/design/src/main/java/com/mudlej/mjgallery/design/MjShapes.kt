package com.mudlej.mjgallery.design

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toPath
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
enum class MjShape {
    CIRCLE, SQUIRCLE, PILL, OVAL, DIAMOND, PENTAGON, GEM, ARCH, SLANTED, BUN, HEART,
    COOKIE4, COOKIE6, COOKIE7, COOKIE9, COOKIE12, CLOVER4, CLOVER8,
    SUNNY, VERY_SUNNY, BURST, SOFT_BURST, FLOWER, PUFFY;

    internal val polygon: RoundedPolygon
        get() = when (this) {
            CIRCLE -> MaterialShapes.Circle
            SQUIRCLE -> MaterialShapes.Square
            PILL -> MaterialShapes.Pill
            OVAL -> MaterialShapes.Oval
            DIAMOND -> MaterialShapes.Diamond
            PENTAGON -> MaterialShapes.Pentagon
            GEM -> MaterialShapes.Gem
            ARCH -> MaterialShapes.Arch
            SLANTED -> MaterialShapes.Slanted
            BUN -> MaterialShapes.Bun
            HEART -> MaterialShapes.Heart
            COOKIE4 -> MaterialShapes.Cookie4Sided
            COOKIE6 -> MaterialShapes.Cookie6Sided
            COOKIE7 -> MaterialShapes.Cookie7Sided
            COOKIE9 -> MaterialShapes.Cookie9Sided
            COOKIE12 -> MaterialShapes.Cookie12Sided
            CLOVER4 -> MaterialShapes.Clover4Leaf
            CLOVER8 -> MaterialShapes.Clover8Leaf
            SUNNY -> MaterialShapes.Sunny
            VERY_SUNNY -> MaterialShapes.VerySunny
            BURST -> MaterialShapes.Burst
            SOFT_BURST -> MaterialShapes.SoftBurst
            FLOWER -> MaterialShapes.Flower
            PUFFY -> MaterialShapes.Puffy
        }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MjShape.asShape(startAngle: Int = 0): Shape = polygon.toShape(startAngle)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Modifier.mjMorphBackground(
    from: MjShape,
    to: MjShape,
    progress: () -> Float,
    color: () -> Color,
    rotationDegrees: () -> Float = { 0f },
): Modifier {
    val morph = remember(from, to) { Morph(from.polygon, to.polygon) }
    val path = remember { Path() }
    val matrix = remember { Matrix() }
    return drawBehind {
        morph.toPath(progress().coerceIn(-0.25f, 1.25f), path)
        matrix.reset()
        matrix.scale(size.width, size.height)
        path.transform(matrix)
        path.translate(size.center - path.getBounds().center)
        rotate(rotationDegrees()) { drawPath(path, color()) }
    }
}
