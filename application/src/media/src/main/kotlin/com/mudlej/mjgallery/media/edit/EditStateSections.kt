package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.media.edit.EditStateTags as T

internal object EditStateSections {
    fun write(recipe: EditRecipe, out: EditStateWriter) = with(recipe) {
        out.section(T.CORE) {
            int(version)
            int(crop.left); int(crop.top); int(crop.right); int(crop.bottom)
            byte(orientation.quarterTurns); bool(orientation.mirrored)
        }
        if (!tone.isIdentity) out.section(T.TONE) {
            with(tone) { listOf(exposure, brightness, contrast, highlights, shadows, blackPoint, saturation, vibrance, warmth, tint) }
                .forEach(::int)
        }
        video?.let { edit ->
            out.section(T.VIDEO) {
                list(edit.parts) { long(it.startMs); long(it.endMs) }
                bool(edit.muted); int(edit.volume); int(edit.speed.hundredths)
            }
        }
        if (!warp.isIdentity) out.section(T.WARP) { int(warp.straighten); int(warp.vertical); int(warp.horizontal) }
        if (!detail.isIdentity) out.section(T.DETAIL) { int(detail.sharpness); int(detail.clarity); int(detail.noiseReduction) }
        if (finish != EditFinish.NONE) out.section(T.FINISH) { int(finish.vignette); int(finish.grain); long(finish.grainSeed) }
        if (hides.isNotEmpty()) out.section(T.HIDES) { list(hides) { hide(it) } }
        if (marks.isNotEmpty()) out.section(T.MARKS) { list(marks) { mark(it) } }
        if (patches.isNotEmpty()) out.section(T.PATCHES) {
            list(patches) { long(it.id); with(it.frame) { int(left); int(top); int(right); int(bottom) }; hash(it.content) }
        }
    }

    fun read(sections: Map<Int, ByteArray>): EditRecipe? {
        fun <V> of(tag: Int, read: EditFieldReader.() -> V): V? = sections[tag]?.let { EditFieldReader.of(it).read() }
        val core = of(T.CORE) {
            val version = int()
            val crop = EditCrop(int(), int(), int(), int())
            val turns = byte()
            val mirrored = bool()
            check(version == EDIT_RECIPE_VERSION && turns in 0..3)
            EditRecipe(crop, EditOrientation(turns, mirrored), version = version)
        } ?: return null
        val tone = of(T.TONE) {
            val values = List(10) { signed(int()) }
            ToneColor(values[0], values[1], values[2], values[3], values[4], values[5], values[6], values[7], values[8], values[9])
        } ?: ToneColor.IDENTITY
        val video = of(T.VIDEO) {
            VideoEdit(list { VideoRange(long(), long()) }, bool(), int(VIDEO_FULL_VOLUME), VideoSpeed(int(VideoSpeed.NORMAL.hundredths)))
        }
        val warp = of(T.WARP) {
            EditWarp(int().also { check(it in -EditWarp.STRAIGHTEN_LIMIT..EditWarp.STRAIGHTEN_LIMIT) }, signed(int()), signed(int()))
        } ?: EditWarp.NONE
        val detail = of(T.DETAIL) { EditDetail(unsigned(int()), signed(int()), unsigned(int())) } ?: EditDetail.NONE
        val finish = of(T.FINISH) { EditFinish(signed(int()), unsigned(int()), long()) } ?: EditFinish.NONE
        val hides = of(T.HIDES) { list { hide() } }.orEmpty()
        val marks = of(T.MARKS) { list { mark() } }.orEmpty()
        val patches = of(T.PATCHES) {
            list { ErasePatch(long(), EditCrop(int(), int(), int(), int()).also { check(it.width > 0 && it.height > 0) }, hash()) }
        }.orEmpty()
        check(unique(hides.map { it.id }) && unique(marks.map { it.id }) && unique(patches.map { it.id }))
        return core.copy(tone = tone, video = video, warp = warp, detail = detail, finish = finish, hides = hides, marks = marks, patches = patches)
    }

    private fun EditFieldWriter.hide(area: HideArea) {
        long(area.id); byte(area.shape.ordinal); rect(area.frame); byte(area.style.ordinal); int(area.strength); int(area.color)
        if (area.shape == EditShape.STROKE) { hash(checkNotNull(area.points)); float(area.width) }
    }

    private fun EditFieldReader.hide(): HideArea {
        val area = HideArea(long(), enum(EditShape.entries), rect(), enum(HideStyle.entries), unsigned(int()), int(OPAQUE_BLACK))
        return if (area.shape != EditShape.STROKE) area else area.copy(points = hash(), width = size().also { check(it > 0f) })
    }

    private fun EditFieldWriter.mark(mark: MarkItem) {
        long(mark.id)
        byte(mark.kind.ordinal)
        int(mark.color)
        when (mark) {
            is StrokeMark -> { hash(mark.points); rect(mark.bounds); float(mark.width) }
            is LineMark -> { point(mark.start); point(mark.end); float(mark.width) }
            is ShapeMark -> { rect(mark.frame); float(mark.width) }
            is TextMark -> { hash(mark.body); point(mark.center); float(mark.size); string(mark.font); byte(mark.look.ordinal);
                byte(mark.align.ordinal); byte(mark.upright.quarterTurns); bool(mark.upright.mirrored) }
            is PictureMark -> { hash(mark.content); rect(mark.frame); int(mark.pixels.width); int(mark.pixels.height)
                byte(mark.upright.quarterTurns); bool(mark.upright.mirrored) }
        }
    }

    private fun EditFieldReader.mark(): MarkItem {
        val id = long()
        val kind = enum(MarkKind.entries)
        val color = int()
        return when (kind) {
            MarkKind.PEN, MarkKind.HIGHLIGHTER -> StrokeMark(id, kind == MarkKind.HIGHLIGHTER, hash(), rect(), size(), color)
            MarkKind.LINE, MarkKind.ARROW -> LineMark(id, kind == MarkKind.ARROW, point(), point(), size(), color)
            MarkKind.RECTANGLE, MarkKind.ELLIPSE ->
                ShapeMark(id, if (kind == MarkKind.ELLIPSE) EditShape.ELLIPSE else EditShape.RECTANGLE, rect(), size(), color)
            MarkKind.TEXT -> TextMark(id, hash(), point(), size(), color, string(), enum(TextLook.entries, TextLook.PLAIN),
                enum(MarkTextAlign.entries, MarkTextAlign.CENTER),
                EditOrientation(byte().also { check(it in 0..3) }, bool()))
            MarkKind.PICTURE -> PictureMark(id, hash(), rect(), PixelSize(side(), side()), EditOrientation(byte().also { check(it in 0..3) }, bool()))
        }
    }

    private fun EditFieldWriter.hash(hash: ContentHash) = raw(ByteArray(HASH_BYTES) { hash.hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })

    private fun EditFieldReader.hash(): ContentHash = ContentHash(raw(HASH_BYTES).joinToString("") { "%02x".format(it.toInt() and 0xff) })

    private fun EditFieldWriter.point(point: ImagePoint) { float(point.x); float(point.y) }

    private fun EditFieldReader.point() = ImagePoint(finite(float()), finite(float()))

    private fun EditFieldWriter.rect(rect: ImageRect) { float(rect.left); float(rect.top); float(rect.right); float(rect.bottom) }

    private fun EditFieldReader.rect(): ImageRect =
        ImageRect(finite(float()), finite(float()), finite(float()), finite(float())).also { check(it.right >= it.left && it.bottom >= it.top) }

    private fun EditFieldReader.side(): Int = int().also { check(it in 1..PicturePolicy.MAX_SIDE) }

    private fun EditFieldReader.size(): Float = finite(float()).also { check(it >= 0f) }

    private fun <E : Enum<E>> EditFieldReader.enum(entries: List<E>, default: E? = null): E {
        val code = byte(default?.ordinal ?: -1)
        return entries.getOrNull(code) ?: throw IllegalArgumentException()
    }

    private fun signed(value: Int) = value.also { check(it in -EDIT_ADJUSTMENT_LIMIT..EDIT_ADJUSTMENT_LIMIT) }

    private fun unsigned(value: Int) = value.also { check(it in 0..EDIT_ADJUSTMENT_LIMIT) }

    private fun finite(value: Float) = value.also { check(it.isFinite()) }

    private fun unique(ids: List<Long>) = ids.toSet().size == ids.size

    private const val HASH_BYTES = 32
}
