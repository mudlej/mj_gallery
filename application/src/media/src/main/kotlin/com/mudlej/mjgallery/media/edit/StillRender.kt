package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.mudlej.mjgallery.media.privacy.ImageContainer
import kotlin.math.max
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class StillProgress(private val output: StillOutput, private val report: (Int?) -> Unit) {
    private var last = -1

    private val renderShare: Int get() = when (output) {
        StillOutput.JPEG -> 60
        StillOutput.PNG, StillOutput.WEBP_LOSSY, StillOutput.WEBP_LOSSLESS -> 20
        StillOutput.HEIC, StillOutput.HEIF, StillOutput.AVIF -> 30
    }

    fun tiles(done: Int, total: Int) = emit(renderShare * done / total)

    fun encoded() = emit(renderShare + (100 - renderShare) * 9 / 10)

    private fun emit(percent: Int) {
        if (percent == last) return
        last = percent
        report(percent)
    }
}

internal class StillRendered(val size: PixelSize, val map: CarriedGainMap?)

internal class StillRender(
    private val resolver: ContentResolver,
    private val bandPixels: (available: Long, outputPixels: Long, output: StillOutput, decoder: Long, container: ImageContainer) -> Long =
        StillTilePlanner::bandPixels,
) {
    suspend fun render(uri: Uri, format: StillFormat, recipe: EditRecipe, output: StillOutput, available: Long,
        admit: (required: Long, outputPixels: Long) -> Unit, progress: StillProgress, carryMap: Boolean = false,
        markSource: MarkSource = MarkSource.NONE, encode: (Bitmap) -> Unit): StillRendered {
        val header = StillHeaders.read(ImageDecoder.createSource(resolver, uri))
        val crop = recipe.crop
        if (crop.left < 0 || crop.top < 0 || crop.right > header.width || crop.bottom > header.height || crop.width <= 0 || crop.height <= 0) {
            throw Refusal(EditFailure.SOURCE_CHANGED)
        }
        val size = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
        val outputPixels = size.width.toLong() * size.height
        val container = format.container
        val sourcePixels = header.width.toLong() * header.height
        val policy = RegionTiles.policy(container)
        var regions = policy?.let { RegionTiles.open(resolver, uri, container, header, it) }
        var whole: WholeTiles? = null
        try {
            if (regions != null && !regions.matchesWholeDecode(ImageDecoder.createSource(resolver, uri))) {
                regions.close()
                regions = null
            }
            currentCoroutineContext().ensureActive()
            val geometry = PictureGeometry.of(recipe, header.width, header.height)
            val warp = geometry.warp
            if (warp != null && !warp.edges.all { plane -> corners(crop).all { plane.slack(it.x, it.y) >= -QUAD_TOLERANCE } }) {
                throw Refusal(EditFailure.UNSUPPORTED)
            }
            val pictures = PicturePolicy.renderBytes(recipe)
            if (pictures > 0) admit(pictures, 0L)
            val marks = markSource.library(MarkInk.of(header.colorSpace)).of(recipe)
            if (marks != null && marks.missing.isNotEmpty()) throw Refusal(EditFailure.UNREADABLE)
            val strokes = HideStrokeLibrary(markSource.contents).of(recipe)
            if (strokes != null && strokes.missing) throw Refusal(EditFailure.UNREADABLE)
            val pipeline = StillPipeline(recipe, geometry.picture(header.width, header.height), inputs = StageInputs(marks, strokes))
            val sweep = StillSweep(pipeline, crop, geometry)
            val read = if (regions != null) {
                val decoder = StillTilePlanner.decoderMemory(container, format.lossless, sourcePixels)
                StillSourceRead.Bands(bandPixels(available, outputPixels, output, decoder, container), decoder)
            } else StillSourceRead.Whole(sourcePixels, warp == null && inPlace(crop, header, recipe, pipeline))
            val layout = regions?.layout ?: EditOrientation()
            val split = { area: EditCrop, halo: Int ->
                when {
                    read !is StillSourceRead.Bands -> listOf(area)
                    warp != null -> StillTilePlanner.warpBands(area, geometry, header.width, header.height, layout, read.bandPixels, halo,
                        checkNotNull(policy).margin, container != ImageContainer.HEIC && container != ImageContainer.HEIF)
                    else -> StillTilePlanner.bands(area, header.width, header.height, layout, read.bandPixels, checkNotNull(policy).margin + halo)
                }
            }
            val bands = split(crop, sweep.halo)
            val chunks = { band: EditCrop ->
                if (warp != null) StillTilePlanner.warpChunks(band) else StillTilePlanner.chunks(band, StillTilePlanner.chunkPixels(sweep.halo, band.width))
            }
            val taps = if (warp == null) 0L else bands.maxOf { band -> chunks(band).maxOf(sweep::tapPixels) }
            val map = if (carryMap && Build.VERSION.SDK_INT >= 34) {
                UltraHdrMaps.prepare(resolver, uri, header.width, header.height)
            } else null
            val mapMemory = if (Build.VERSION.SDK_INT >= 34 && map != null) mapMemory(map, header, recipe) else 0L
            admit(stillExportMemory(outputPixels, output, read, pipeline.memory, maxOf(size.width, size.height), taps) + mapMemory -
                PicturePolicy.heldBytes(recipe), outputPixels)
            val source: StillTiles = regions ?: WholeTiles(StillDecoder.decode(resolver, uri) { width, height ->
                if (width != header.width || height != header.height) throw Refusal(EditFailure.SOURCE_CHANGED)
            }).also { whole = it }
            if (pipeline.bases.isNotEmpty()) sweep.prepare(SweepSource { source.region(it) }, split, chunks)
            val out = paint(source, bands, chunks, recipe, size, pipeline, sweep, progress, geometry)
            if (out !== whole?.bitmap) {
                regions?.close()
                whole?.close()
                regions = null
                whole = null
            }
            try {
                val carried = if (Build.VERSION.SDK_INT >= 34 && map != null) carry(uri, map, header, recipe, out, marks, strokes) else null
                StillDecoder.relabel(out, source.colorSpace)
                currentCoroutineContext().ensureActive()
                encode(out)
                progress.encoded()
                return StillRendered(size, carried)
            } finally {
                if (Build.VERSION.SDK_INT >= 34 && out.hasGainmap()) out.gainmap?.gainmapContents?.recycle()
                out.recycle()
            }
        } finally {
            regions?.close()
            whole?.close()
        }
    }

    @RequiresApi(34)
    private fun mapMemory(map: GainMapSource, header: StillHeader, recipe: EditRecipe): Long {
        val upright = map.upright
        val exact = if (!MarkGainMap.local(recipe)) null else MarkGainMap.target(PixelSize(header.width, header.height))
        val mapWidth = max(upright.width, exact?.width ?: 0)
        val mapHeight = max(upright.height, exact?.height ?: 0)
        val carried = GainMapResampler.size(recipe.crop, header.width, header.height, mapWidth, mapHeight, recipe.orientation)
        val copies = if (recipe.warp == EditWarp.NONE && recipe.hides.isEmpty()) 1 else 2
        val scaled = if (exact == null) 0L else copies * mapWidth.toLong() * mapHeight * Int.SIZE_BYTES
        return UltraHdrMaps.readMemory(map.image) + scaled +
            UltraHdrMaps.carryMemory(carried.width.toLong() * carried.height, map.image.channels)
    }

    @RequiresApi(34)
    private fun carry(uri: Uri, map: GainMapSource, header: StillHeader, recipe: EditRecipe, out: Bitmap, marks: MarkSet?,
        strokes: HideStrokes?): CarriedGainMap {
        val read = UltraHdrMaps.read(resolver, uri, map) ?: throw Refusal(EditFailure.UNREADABLE)
        val picture = PixelSize(header.width, header.height)
        val warp = PictureWarp.of(recipe.warp, header.width, header.height)
        val plane = if (!MarkGainMap.local(recipe)) GainMapResampler.carry(read, header.width, header.height, recipe.crop, recipe.orientation, warp)
            else GainMapResampler.carry(MarkGainMap.exact(read, picture, MarkGainMap.target(picture), recipe, marks, strokes,
                gainNeutral(map.metadata, read.channels), warp), header.width, header.height, recipe.crop, recipe.orientation)
        UltraHdrMaps.attach(out, plane, map.metadata)
        return CarriedGainMap(plane, UltraHdrMaps.describe(map.metadata))
    }

    private fun corners(crop: EditCrop) = listOf(PlanePoint(crop.left.toDouble(), crop.top.toDouble()),
        PlanePoint(crop.right.toDouble(), crop.top.toDouble()), PlanePoint(crop.left.toDouble(), crop.bottom.toDouble()),
        PlanePoint(crop.right.toDouble(), crop.bottom.toDouble()))

    private fun inPlace(crop: EditCrop, header: StillHeader, recipe: EditRecipe, pipeline: StillPipeline): Boolean =
        crop.isFull(header.width, header.height) && recipe.orientation.isIdentity && pipeline.perPixel

    private suspend fun paint(source: StillTiles, bands: List<EditCrop>, chunks: (EditCrop) -> List<EditCrop>, recipe: EditRecipe,
        size: PixelSize, pipeline: StillPipeline, sweep: StillSweep, progress: StillProgress, geometry: PictureGeometry): Bitmap {
        val crop = recipe.crop
        val orientation = recipe.orientation
        val whole = (source as? WholeTiles)?.takeIf {
            geometry.warp == null && crop.isFull(source.width, source.height) && orientation.isIdentity && pipeline.perPixel
        }
        if (whole != null && pipeline.isEmpty) return whole.bitmap
        val parts = bands.map(chunks)
        val total = parts.sumOf { it.size }
        val largest = parts.maxOf { list -> list.maxOf { it.width * it.height } }
        val turned = if (orientation.isIdentity) null else IntArray(largest)
        var out: Bitmap? = whole?.bitmap
        var done = 0
        try {
            bands.forEachIndexed { index, band ->
                currentCoroutineContext().ensureActive()
                source.region(sweep.regionArea(band)).use { region ->
                    val target = out ?: Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888, region.alpha, StillDecoder.srgb())
                        .also {
                            it.isPremultiplied = region.premultiplied
                            out = it
                        }
                    for (part in parts[index]) {
                        currentCoroutineContext().ensureActive()
                        val pixels = sweep.chunk(region, part)
                        val width = part.width
                        val local = EditCrop(part.left - crop.left, part.top - crop.top, part.right - crop.left, part.bottom - crop.top)
                        if (turned == null) target.setPixels(pixels, 0, width, local.left, local.top, width, part.height)
                        else {
                            EditGeometry.orientInto(pixels, width, part.height, orientation, turned)
                            val placed = EditGeometry.toDisplay(local, crop.width, crop.height, orientation)
                            target.setPixels(turned, 0, placed.width, placed.left, placed.top, placed.width, placed.height)
                        }
                        progress.tiles(++done, total)
                    }
                }
            }
            return checkNotNull(out)
        } catch (failure: Throwable) {
            if (whole == null) out?.recycle()
            throw failure
        }
    }
}

private const val QUAD_TOLERANCE = 0.01
