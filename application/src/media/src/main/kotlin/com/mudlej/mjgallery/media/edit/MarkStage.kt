package com.mudlej.mjgallery.media.edit

fun interface EditContents {
    suspend fun read(hash: ContentHash): ByteArray?

    companion object {
        val NONE = EditContents { null }
    }
}

internal class MarkSource(val contents: EditContents, val painter: MarkTextPainter?, val pictures: PictureDecoder? = null) {
    fun library(ink: (Int) -> Int) = MarkLibrary(contents, painter, PictureTextures(pictures, ink), ink)

    companion object {
        val NONE = MarkSource(EditContents.NONE, null)
    }
}

internal class StageInputs(val marks: MarkSet? = null, val strokes: HideStrokes? = null) {
    companion object {
        val NONE = StageInputs()
    }
}

internal class MarkLibrary(private val contents: EditContents, private val painter: MarkTextPainter?,
    private val textures: PictureTextures? = null, private val ink: (Int) -> Int) {
    private val strokes = HashMap<ContentHash, FloatArray>()
    private val texts = HashMap<ContentHash, MarkTextBody>()
    private val extents = HashMap<Pair<ContentHash, String>, TextExtent>()

    suspend fun of(recipe: EditRecipe, pictures: Boolean = true): MarkSet? {
        if (recipe.marks.isEmpty()) return null
        val missing = HashSet<ContentHash>()
        val points = HashMap<ContentHash, FloatArray>()
        val bodies = HashMap<Pair<ContentHash, String>, Pair<MarkTextBody, TextExtent>>()
        for (mark in recipe.marks) when (mark) {
            is StrokeMark -> (strokes[mark.points] ?: contents.read(mark.points)?.let(StrokePoints::decode)?.also { strokes[mark.points] = it })
                ?.let { points[mark.points] = it } ?: missing.add(mark.points)
            is TextMark -> {
                val body = texts[mark.body] ?: contents.read(mark.body)?.let(MarkTextBody::decode)?.also { texts[mark.body] = it }
                if (body == null || painter == null) missing.add(mark.body)
                else bodies[mark.body to mark.font] = body to extents.getOrPut(mark.body to mark.font) { painter.measure(body, mark.font) }
            }
            is LineMark, is ShapeMark, is PictureMark -> Unit
        }
        val placed = recipe.marks.filterIsInstance<PictureMark>().takeIf { pictures }.orEmpty()
        val drawn = if (placed.isEmpty()) emptyMap() else textures?.of(placed, contents).orEmpty()
        placed.forEach { if (drawn[it.content]?.let { texture -> texture.width == it.pixels.width && texture.height == it.pixels.height } != true) missing.add(it.content) }
        return MarkSet(points, bodies, missing, painter, ink, drawn)
    }
}

internal class MarkSet(
    val points: Map<ContentHash, FloatArray>,
    val texts: Map<Pair<ContentHash, String>, Pair<MarkTextBody, TextExtent>>,
    val missing: Set<ContentHash>,
    val painter: MarkTextPainter?,
    val ink: (Int) -> Int,
    val pictures: Map<ContentHash, PictureTexture> = emptyMap(),
)

internal object MarksStage : PictureStageFactory {
    override val slot = PictureSlot.MARKS
    private const val COVER_BYTES = 4L * (1 shl 14)
    private const val WORKERS = 4

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? = null

    override fun create(recipe: EditRecipe, picture: PixelSize, inputs: StageInputs): PictureStage? {
        if (recipe.marks.isEmpty()) return null
        return Marks(recipe, picture, inputs.marks ?: return null)
    }

    override fun key(recipe: EditRecipe): Any? = recipe.marks.ifEmpty { null }

    override fun tiles(recipe: EditRecipe, picture: PixelSize, width: Int): Long = when {
        recipe.marks.isEmpty() -> 0L
        recipe.marks.any { it is TextMark } -> WORKERS * COVER_BYTES + TileCache.BYTES
        else -> WORKERS * COVER_BYTES
    } + PicturePolicy.renderBytes(recipe)

    private class Marks(private val recipe: EditRecipe, private val picture: PixelSize, private val set: MarkSet) : PictureStage {
        override val slot = PictureSlot.MARKS
        private val warp = PictureWarp.of(recipe.warp, picture.width, picture.height)

        override fun on(frame: StageFrame): StageRows {
            val space = MarkSpace.array(warp, frame)
            val cache = TileCache()
            val work: List<Any> = recipe.marks.mapNotNull { mark -> drawn(mark, space, frame, cache) }
            val covers = ThreadLocal.withInitial { MarkRaster.Cover() }
            return StageRows { pixels, from, to ->
                val cover = covers.get()
                for (item in work) when (item) {
                    is InkShape -> MarkRaster.paint(item, pixels, frame.width, from, to, cover)
                    is TextTiles -> item.paint(pixels, frame.width, from, to)
                    is PlacedPicture -> item.paint(pixels, frame.width, from, to)
                }
            }
        }

        private fun drawn(mark: MarkItem, space: MarkSpace, frame: StageFrame, cache: TileCache): Any? {
            if (mark is PictureMark) return set.pictures[mark.content]?.let { PlacedPicture(mark, it, warp, frame) }
            val color = set.ink(mark.color)
            if (mark is TextMark) {
                val (body, extent) = set.texts[mark.body to mark.font] ?: return null
                val painter = set.painter ?: return null
                return TextTiles(painter, body, mark, color, TextPlacement.of(mark, extent, picture, space), frame.width, frame.height, cache)
            }
            val points = if (mark is StrokeMark) set.points[mark.points] ?: return null else null
            val lines = MarkShapes.lines(mark, picture, points)
            val width = when (mark) {
                is StrokeMark -> mark.width
                is LineMark -> mark.width
                is ShapeMark -> mark.width
                else -> 0f
            }
            val extent = MarkShapes.extent(mark) ?: return null
            val centre = PlanePoint((extent.left + extent.right) / 2.0, (extent.top + extent.bottom) / 2.0)
            val opacity = if (mark is StrokeMark && mark.highlighter) MarkShapes.HIGHLIGHTER_OPACITY else MarkRaster.ONE
            return MarkShapes.shape(lines, MarkShapes.widthPixels(width, picture), centre, space, color, opacity)
        }
    }
}
