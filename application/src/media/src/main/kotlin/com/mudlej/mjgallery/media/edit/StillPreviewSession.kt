package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object StillPreviewBudget {
    const val MAX_SIDE = 2048
    const val WHOLE_BYTES = 128L shl 20
    const val BYTES_PER_PIXEL = 32L
    const val AREA_BYTES = 48L shl 20
    const val AREA_BYTES_PER_PIXEL = 20L
    const val MAX_PIXELS = WHOLE_BYTES / BYTES_PER_PIXEL
    const val AREA_PIXELS = AREA_BYTES / AREA_BYTES_PER_PIXEL

    fun box(width: Int, height: Int, maxWidth: Int, maxHeight: Int): PixelSize {
        var scale = min(1.0, min(min(maxWidth, MAX_SIDE).toDouble() / width, min(maxHeight, MAX_SIDE).toDouble() / height))
        val pixels = width.toDouble() * height * scale * scale
        if (pixels > MAX_PIXELS) scale *= kotlin.math.sqrt(MAX_PIXELS / pixels)
        return PixelSize((width * scale).roundToInt().coerceIn(1, width), (height * scale).roundToInt().coerceIn(1, height))
    }

    fun sample(area: EditCrop, width: Int, height: Int): Int {
        var sample = 1
        while (area.width / (2 * sample) >= width && area.height / (2 * sample) >= height) sample *= 2
        while ((area.width.toLong() / sample) * (area.height.toLong() / sample) > AREA_PIXELS) sample *= 2
        return sample
    }
}

internal class StillPreviewSession(
    override val source: StillSource,
    override val original: Bitmap,
    private val pixels: IntArray,
    private val width: Int,
    private val height: Int,
    private val colorSpace: ColorSpace,
    private val areas: StillAreaRead? = null,
    private val painter: MarkTextPainter? = null,
    private val pictures: PictureDecoder? = null,
) : StillEditSession {
    private var marks: MarkLibrary? = null
    private var textures: PictureTextures? = null
    private var strokes: HideStrokeLibrary? = null
    private var contents: EditContents? = null
    private val picture = PixelSize(source.width, source.height)
    private val whole = EditCrop(0, 0, source.width, source.height)
    private val renders = Mutex()
    private val lock = Any()
    private val outputs = arrayOfNulls<Bitmap>(OUTPUTS)
    private var scratch = IntArray(pixels.size)
    private var cache: IntArray? = null
    private var cached: Any? = null
    private var spare: IntArray? = null
    private var next = 0
    private var closed = false
    private var released = false
    private var decodedArea: Triple<Int, EditCrop, AreaPixels>? = null
    private var areaOriginal: Bitmap? = null
    private var areaWork = IntArray(0)
    private val wholeCache = StageCache()
    private val areaCache = StageCache()
    private var warpedPixels: IntArray? = null
    private var warpedFor: EditWarp? = null
    private var warpedMap: Pair<Any, Any>? = null
    private var areaFor: Any? = null
    private var areaInput = IntArray(0)
    private var denoised: IntArray? = null
    private var draft: StillPreviewSession? = null
    private var areaPre: IntArray? = null
    private var areaSpare: IntArray? = null
    private var areaPreFor: Any? = null
    private var denoisedFor: Any? = null
    private val bases = HashMap<PictureSlot, Pair<Any, StageBase>>()
    private var lookBase: Pair<Any, LookBase>? = null
    private val marked = MarkedPreview()
    private var lateBases: Pair<Any, List<StageBase>>? = null
    private var hiddenMap: Pair<Any, Any>? = null

    override suspend fun render(recipe: EditRecipe, finish: Boolean): Bitmap = try {
        renders.withLock {
            if (closed) throw CancellationException("Edit session closed")
            val drawn = if (recipe.marks.isEmpty()) null else withContext(Dispatchers.Default) { marks?.of(recipe) }
            val brushed = strokes?.of(recipe)
            val pipeline = StillPipeline(recipe, picture, finish, StageInputs(drawn, brushed))
            val warp = PictureWarp.of(recipe.warp, source.width, source.height)
            if (pipeline.isEmpty && warp == null) return@withLock original
            withContext(Dispatchers.Default) {
                val frame = StageFrame.of(whole, width, height, picture, recipe.crop, wholeCache)
                val result = marked.appended(recipe, finish, picture, StageInputs(drawn, brushed), frame) ?: run {
                    val input = warped(warp, frame)
                    adoptBases(pipeline, warp, recipe)
                    val base = preColoured(pipeline, frame, recipe, input)
                    (if (pipeline.colour.isEmpty()) base else runStages(pipeline.colour, scratch, frame, spare(pipeline.colour), base))
                        .also { marked.keep(recipe, finish, it); keepLate(pipeline, recipe, finish) }
                }
                val map = if (Build.VERSION.SDK_INT >= 34) hidden(gainmap(warp, recipe, drawn), recipe, brushed) else null
                synchronized(lock) {
                    if (closed) throw CancellationException("Edit session closed")
                    val slot = next
                    next = (next + 1) % OUTPUTS
                    val target = outputs[slot] ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, original.hasAlpha(),
                        StillDecoder.srgb()).also { outputs[slot] = it }
                    if (Build.VERSION.SDK_INT >= 34 && original.hasGainmap()) target.gainmap = map as android.graphics.Gainmap?
                    target.setHasAlpha(original.hasAlpha() || warp != null)
                    StillDecoder.relabel(target, StillDecoder.srgb())
                    target.setPixels(result, 0, width, 0, 0, width, height)
                    StillDecoder.relabel(target, colorSpace)
                    target
                }
            }
        }
    } finally {
        releaseIfIdle()
    }

    private suspend fun warped(warp: PictureWarp?, frame: StageFrame): IntArray {
        if (warp == null) return pixels
        warpedPixels?.takeIf { warpedFor == warp.warp }?.let { return it }
        val target = warpedPixels ?: IntArray(pixels.size)
        WarpResampler.run(warp, WarpTaps(pixels, width, height, scaleX = width.toDouble() / source.width,
            scaleY = height.toDouble() / source.height), frame, target, clear = true)
        warpedPixels = target
        warpedFor = warp.warp
        return target
    }

    @androidx.annotation.RequiresApi(34)
    private fun gainmap(warp: PictureWarp?, recipe: EditRecipe, drawn: MarkSet?): Any? {
        val map = original.gainmap ?: return null
        if (warp == null && drawn == null) return map
        val key = listOf(warp?.warp, recipe.marks)
        warpedMap?.takeIf { it.first == key }?.let { return it.second }
        val contents = map.gainmapContents
        val channels = when (contents.config) {
            Bitmap.Config.ALPHA_8 -> 1
            Bitmap.Config.ARGB_8888 -> 3
            else -> return map
        }
        val plane = UltraHdrMaps.plane(contents, channels)
        if (drawn != null) MarkGainMap.neutralise(plane, picture, recipe, drawn, gainNeutral(map, channels))
        val shown = if (warp == null) plane else GainMapResampler.warped(plane, source.width, source.height, whole, warp)
        return withContents(map, UltraHdrMaps.bitmap(shown)).also { warpedMap = key to it }
    }

    @androidx.annotation.RequiresApi(34)
    private fun hidden(map: Any?, recipe: EditRecipe, brushed: HideStrokes?): Any? {
        if (map !is android.graphics.Gainmap || recipe.hides.isEmpty()) return map
        val key = listOf(map, recipe.warp, recipe.hides)
        hiddenMap?.takeIf { it.first == key }?.let { return it.second }
        return NeutralGainMap.preview(map, recipe, picture, brushed).also { hiddenMap = key to it }
    }

    private suspend fun preColoured(pipeline: StillPipeline, frame: StageFrame, recipe: EditRecipe, input: IntArray): IntArray {
        if (pipeline.preColour.isEmpty()) return input
        val key = StillPipeline.preColourKey(recipe)
        cache?.takeIf { cached == key }?.let { return it }
        val noise = pipeline.preColour.first().takeIf { it.slot == PictureSlot.NOISE && pipeline.preColour.size > 1 }
        if (noise == null) denoised = null
        val from = if (noise == null) input else {
            val noiseKey = listOf(NoiseStage.key(recipe), recipe.warp)
            denoised?.takeIf { denoisedFor == noiseKey } ?: runStages(listOf(noise), denoised ?: IntArray(pixels.size), frame, null, input)
                .also {
                    denoised = it
                    denoisedFor = noiseKey
                }
        }
        val target = cache ?: IntArray(pixels.size)
        val result = runStages(if (noise == null) pipeline.preColour else pipeline.preColour.drop(1), target, frame, scratch, from)
        if (result !== target) scratch = target
        cache = result
        cached = key
        return result
    }

    private suspend fun adoptBases(pipeline: StillPipeline, warp: PictureWarp?, recipe: EditRecipe) {
        for (stage in pipeline.bases) {
            if (stage is LateBaseStage) continue
            val fresh = stage.base(whole)
            val key = listOf(recipe.warp, fresh.key)
            val kept = bases[stage.slot]?.takeIf { it.first == key }?.second ?: run {
                val frame = StageFrame.of(whole, width, height, picture, recipe.crop, wholeCache)
                fresh.collect(warped(warp, frame), frame, EditCrop(0, 0, width, height))
                fresh.complete()
                bases[stage.slot] = key to fresh
                fresh
            }
            stage.adopt(kept)
        }
    }

    private fun keepLate(pipeline: StillPipeline, recipe: EditRecipe, finish: Boolean) {
        val late = pipeline.bases.filterIsInstance<LateBaseStage>()
        lateBases = if (late.isEmpty()) null else StillPipeline.key(recipe, finish) to late.map { checkNotNull(it.adopted) }
    }

    private suspend fun adoptLate(pipeline: StillPipeline, recipe: EditRecipe, finish: Boolean, warp: PictureWarp?) {
        val late = pipeline.bases.filterIsInstance<LateBaseStage>()
        if (late.isEmpty()) return
        val kept = lateBases?.takeIf { it.first == StillPipeline.key(recipe, finish) }?.second
        if (kept != null) return late.zip(kept).forEach { (stage, base) -> stage.adopt(base) }
        withContext(Dispatchers.Default) {
            val frame = StageFrame.of(whole, width, height, picture, recipe.crop, wholeCache)
            val base = preColoured(pipeline, frame, recipe, warped(warp, frame))
            runStages(pipeline.colour, scratch, frame, spare(pipeline.colour), base)
        }
        keepLate(pipeline, recipe, finish)
    }

    private fun spare(stages: List<PictureStage>): IntArray? =
        if (stages.none { it is NeighbourStage }) null else spare ?: IntArray(pixels.size).also { spare = it }

    override suspend fun renderArea(recipe: EditRecipe, area: EditCrop, width: Int, height: Int, finish: Boolean): StillAreaView? {
        val reader = areas ?: return null
        return try {
            renders.withLock {
                if (closed) throw CancellationException("Edit session closed")
                withContext(Dispatchers.IO) {
                    val warp = PictureWarp.of(recipe.warp, source.width, source.height)
                    var sample = StillPreviewBudget.sample(area, max(1, width), max(1, height))
                    val drawn = marks?.of(recipe)
                    val brushed = strokes?.of(recipe)
                    val pipeline = StillPipeline(recipe, picture, finish, StageInputs(drawn, brushed))
                    adoptBases(pipeline, warp, recipe)
                    adoptLate(pipeline, recipe, finish, warp)
                    val halo = pipeline.halo(sample.toDouble()) * sample
                    val read = EditCrop(max(0, area.left - halo), max(0, area.top - halo), min(picture.width, area.right + halo),
                        min(picture.height, area.bottom + halo))
                    val under = { step: Int -> warp?.sourceArea(read)?.let { grownArea(it, WARP_TAPS * step) } ?: read }
                    while (under(sample).let { (it.width.toLong() / sample) * (it.height.toLong() / sample) } > StillPreviewBudget.AREA_PIXELS) sample *= 2
                    val from = under(sample)
                    val decoded = decodedArea?.takeIf { it.first == sample && it.second == from }?.third ?: reader.read(from, sample).also {
                        areaOriginal = null
                        decodedArea = Triple(sample, from, it)
                    }
                    val frame = if (warp == null) StageFrame.of(decoded.area, decoded.width, decoded.height, picture, recipe.crop, areaCache)
                        else StageFrame.of(read, max(1, (read.width + sample - 1) / sample), max(1, (read.height + sample - 1) / sample), picture,
                            recipe.crop, areaCache)
                    val count = frame.width * frame.height
                    val key = listOf(recipe.warp, sample, from, read)
                    if (areaFor != key) {
                        areaOriginal = null
                        areaFor = key
                        if (warp != null) {
                            if (areaInput.size < count) areaInput = IntArray(count)
                            WarpResampler.run(warp, WarpTaps(decoded.pixels, decoded.width, decoded.height, decoded.area.left.toDouble(),
                                decoded.area.top.toDouble(), decoded.width.toDouble() / decoded.area.width,
                                decoded.height.toDouble() / decoded.area.height), frame, areaInput, clear = true)
                        }
                    }
                    val input = if (warp == null) decoded.pixels else areaInput
                    if (areaWork.size < count) areaWork = IntArray(count)
                    val result = if (pipeline.isEmpty) input else withContext(Dispatchers.Default) {
                        val before = areaPreColoured(pipeline, frame, listOf(key, StillPipeline.preColourKey(recipe)), input, count)
                        if (pipeline.colour.isEmpty()) before else runStages(pipeline.colour, areaWork, frame, null, before)
                    }
                    val inner = inner(frame, area)
                    val map = if (Build.VERSION.SDK_INT >= 34) hidden(gainmap(warp, recipe, drawn), recipe, brushed) else null
                    val original = areaOriginal ?: bitmap(input, frame, inner, map, warp != null).also { areaOriginal = it }
                    val view = StillAreaView(covered(frame, inner),
                        if (pipeline.isEmpty) original else bitmap(result, frame, inner, map, warp != null), original)
                    if (closed) reader.close()
                    view
                }
            }
        } finally {
            releaseIfIdle()
        }
    }

    private suspend fun areaPreColoured(pipeline: StillPipeline, frame: StageFrame, key: Any, input: IntArray, count: Int): IntArray {
        if (pipeline.preColour.isEmpty()) return input
        areaPre?.takeIf { areaPreFor == key }?.let { return it }
        val target = areaPre?.takeIf { it.size >= count } ?: IntArray(count)
        val other = areaSpare?.takeIf { it.size >= count } ?: IntArray(count)
        val result = runStages(pipeline.preColour, target, frame, other, input)
        areaPre = result
        areaSpare = if (result === target) other else target
        areaPreFor = key
        return result
    }

    private fun inner(frame: StageFrame, area: EditCrop): EditCrop {
        val left = ((area.left - frame.left) / frame.stepX).toInt().coerceIn(0, frame.width - 1)
        val top = ((area.top - frame.top) / frame.stepY).toInt().coerceIn(0, frame.height - 1)
        val right = kotlin.math.ceil((area.right - frame.left) / frame.stepX).toInt().coerceIn(left + 1, frame.width)
        val bottom = kotlin.math.ceil((area.bottom - frame.top) / frame.stepY).toInt().coerceIn(top + 1, frame.height)
        return EditCrop(left, top, right, bottom)
    }

    private fun covered(frame: StageFrame, inner: EditCrop): EditCrop = EditCrop((frame.left + inner.left * frame.stepX).toInt(),
        (frame.top + inner.top * frame.stepY).toInt(), min(picture.width, kotlin.math.ceil(frame.left + inner.right * frame.stepX).toInt()),
        min(picture.height, kotlin.math.ceil(frame.top + inner.bottom * frame.stepY).toInt()))

    private fun grownArea(rect: EditCrop, by: Int) = EditCrop(max(0, rect.left - by), max(0, rect.top - by),
        min(source.width, rect.right + by), min(source.height, rect.bottom + by))

    private fun bitmap(values: IntArray, frame: StageFrame, inner: EditCrop, map: Any?, alpha: Boolean): Bitmap =
        Bitmap.createBitmap(inner.width, inner.height, Bitmap.Config.ARGB_8888, original.hasAlpha() || alpha, StillDecoder.srgb()).also {
            it.setPixels(values, inner.top * frame.width + inner.left, frame.width, 0, 0, inner.width, inner.height)
            StillDecoder.relabel(it, colorSpace)
            if (Build.VERSION.SDK_INT >= 34 && map is android.graphics.Gainmap) it.gainmap = areaGainmap(map, covered(frame, inner), picture)
        }

    override fun leaveArea() {
        if (!renders.tryLock()) return
        try {
            areas?.close()
            decodedArea = null
            areaOriginal = null
            areaWork = IntArray(0)
            areaInput = IntArray(0)
            areaPre = null
            areaSpare = null
            areaPreFor = null
            areaFor = null
            areaCache.clear()
        } finally {
            renders.unlock()
            releaseIfIdle()
        }
    }

    override suspend fun renderDraft(recipe: EditRecipe, finish: Boolean): Bitmap {
        val half = try {
            renders.withLock {
                if (closed) throw CancellationException("Edit session closed")
                draft ?: withContext(Dispatchers.Default) {
                    stillPreviewDraft(source, original, pixels, width, height, colorSpace, painter)
                }?.also { half ->
                    contents?.let { half.useContents(it, textures) }
                    draft = half
                }
            } ?: return render(recipe, finish)
        } finally {
            releaseIfIdle()
        }
        return half.render(recipe, finish)
    }

    override suspend fun renderLooks(recipe: EditRecipe, looks: List<EditRecipe>, side: Int): List<Bitmap> = try {
        renders.withLock {
            if (closed) throw CancellationException("Edit session closed")
            withContext(Dispatchers.Default) {
                val key = listOf(StillPipeline.preColourKey(recipe), recipe.crop, side)
                val base = lookBase?.takeIf { it.first == key }?.second ?: run {
                    val pipeline = StillPipeline(recipe, picture)
                    val warp = PictureWarp.of(recipe.warp, source.width, source.height)
                    val frame = StageFrame.of(whole, width, height, picture, recipe.crop, wholeCache)
                    val input = warped(warp, frame)
                    adoptBases(pipeline, warp, recipe)
                    LookBase.of(preColoured(pipeline, frame, recipe, input), width, height, picture, recipe.crop, side).also { lookBase = key to it }
                }
                val alpha = original.hasAlpha() || recipe.warp != EditWarp.NONE
                looks.map { look ->
                    val size = base.frame.width
                    Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888, alpha, StillDecoder.srgb()).also {
                        it.setPixels(base.render(look), 0, size, 0, 0, size, size)
                        StillDecoder.relabel(it, colorSpace)
                    }
                }
            }
        }
    } finally {
        releaseIfIdle()
    }

    override fun useContents(contents: EditContents) = useContents(contents, null)

    fun useContents(contents: EditContents, shared: PictureTextures?) {
        this.contents = contents
        val ink = MarkInk.of(colorSpace)
        val textures = shared ?: PictureTextures(pictures, ink)
        this.textures = textures
        marks = MarkLibrary(contents, painter, textures, ink)
        strokes = HideStrokeLibrary(contents)
        draft?.useContents(contents, textures)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        draft?.close()
        releaseIfIdle()
    }

    private fun releaseIfIdle() {
        if (!closed || !renders.tryLock()) return
        try {
            synchronized(lock) {
                if (released) return
                released = true
                original.recycle()
                outputs.forEach { it?.recycle() }
            }
            areas?.close()
        } finally {
            renders.unlock()
        }
    }

    private companion object {
        const val OUTPUTS = 3
        const val WARP_TAPS = 4
    }
}
