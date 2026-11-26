package com.mudlej.mjgallery.media.edit

import kotlin.math.abs

enum class LookFamily { NONE, NATURAL, WARM, COOL, FADED, DRAMATIC, MONO }

class Look internal constructor(val id: String, val family: LookFamily, val tone: ToneColor, val vignette: Int = 0, val grain: Int = 0) {
    private val full = Looks.fields(tone, vignette, grain)

    init {
        require(full.withIndex().all { (index, value) -> value in Looks.range(index) }) { id }
    }

    val usesFinish: Boolean get() = vignette != 0 || grain != 0

    fun tone(strength: Int): ToneColor = scaled(strength).let {
        ToneColor(it[0], it[1], it[2], it[3], it[4], it[5], it[6], it[7], it[8], it[9])
    }

    fun vignette(strength: Int): Int = scale(vignette, strength)

    fun grain(strength: Int): Int = scale(grain, strength)

    internal fun scaled(strength: Int): IntArray = IntArray(full.size) { scale(full[it], strength) }

    internal fun matches(values: IntArray, strength: Int, fields: Int): Boolean {
        for (index in 0 until fields) if (scale(full[index], strength) != values[index]) return false
        return true
    }

    override fun toString() = id

    private companion object {
        fun scale(value: Int, strength: Int): Int {
            require(strength in 0..Looks.FULL)
            return if (value >= 0) (value * strength + 50) / 100 else -((-value * strength + 50) / 100)
        }
    }
}

data class LookChoice(val look: Look, val strength: Int)

object Looks {
    const val FULL = 100
    private const val TONE_FIELDS = 10
    private const val ALL_FIELDS = 12

    val NONE = Look("none", LookFamily.NONE, ToneColor.IDENTITY)

    val all: List<Look> = listOf(
        NONE,
        Look("vivid", LookFamily.NATURAL, ToneColor(contrast = 15, highlights = -10, shadows = 10, saturation = 25, vibrance = 30)),
        Look("bright", LookFamily.NATURAL, ToneColor(exposure = 10, brightness = 20, highlights = -15, shadows = 20, vibrance = 10)),
        Look("soft", LookFamily.NATURAL, ToneColor(contrast = -20, highlights = -20, shadows = 15, blackPoint = -10, saturation = -10)),
        Look("clear", LookFamily.NATURAL, ToneColor(contrast = 20, highlights = -25, shadows = 25, blackPoint = 10, vibrance = 15)),
        Look("rich", LookFamily.NATURAL, ToneColor(brightness = -10, contrast = 25, shadows = 5, blackPoint = 15, saturation = 15, vibrance = 20)),
        Look("fresh", LookFamily.NATURAL, ToneColor(exposure = 5, contrast = 10, highlights = -10, vibrance = 20, warmth = 5)),
        Look("warm", LookFamily.WARM, ToneColor(contrast = 5, vibrance = 10, warmth = 40)),
        Look("golden", LookFamily.WARM, ToneColor(brightness = 10, highlights = -15, saturation = 10, warmth = 55, tint = 10)),
        Look("sunset", LookFamily.WARM, ToneColor(contrast = 15, shadows = -10, saturation = 15, warmth = 80, tint = 20)),
        Look("honey", LookFamily.WARM, ToneColor(brightness = 10, contrast = -10, blackPoint = -15, saturation = -5, warmth = 45, tint = 5)),
        Look("autumn", LookFamily.WARM, ToneColor(contrast = 20, saturation = 20, vibrance = 20, warmth = 50, tint = 10)),
        Look("cool", LookFamily.COOL, ToneColor(vibrance = 10, warmth = -40)),
        Look("dusk", LookFamily.COOL, ToneColor(exposure = -10, contrast = 15, shadows = -10, warmth = -65, tint = 15)),
        Look("frost", LookFamily.COOL, ToneColor(brightness = 20, contrast = -10, highlights = 10, saturation = -25, warmth = -50)),
        Look("ocean", LookFamily.COOL, ToneColor(contrast = 10, vibrance = 25, warmth = -45, tint = -10)),
        Look("mint", LookFamily.COOL, ToneColor(brightness = 10, contrast = -10, blackPoint = -10, warmth = -30, tint = -25)),
        Look("faded", LookFamily.FADED, ToneColor(contrast = -30, blackPoint = -40, saturation = -20)),
        Look("matte", LookFamily.FADED, ToneColor(contrast = -15, highlights = -20, blackPoint = -50, saturation = -10)),
        Look("pastel", LookFamily.FADED, ToneColor(brightness = 25, contrast = -25, blackPoint = -20, saturation = -30, tint = 10)),
        Look("film", LookFamily.FADED, ToneColor(contrast = 10, highlights = -15, blackPoint = -25, saturation = -15, warmth = 10),
            vignette = 25, grain = 30),
        Look("vintage", LookFamily.FADED, ToneColor(contrast = -20, blackPoint = -35, saturation = -30, warmth = 30, tint = 10),
            vignette = 40, grain = 40),
        Look("dramatic", LookFamily.DRAMATIC, ToneColor(contrast = 50, highlights = -30, shadows = -20, blackPoint = 20, saturation = 10),
            vignette = 30),
        Look("moody", LookFamily.DRAMATIC, ToneColor(exposure = -15, contrast = 30, shadows = -15, saturation = -25, warmth = -10),
            vignette = 35),
        Look("bold", LookFamily.DRAMATIC, ToneColor(contrast = 40, blackPoint = 15, saturation = 40, vibrance = 20)),
        Look("deep", LookFamily.DRAMATIC, ToneColor(exposure = -25, contrast = 35, highlights = -20, blackPoint = 25, vibrance = 15),
            vignette = 50),
        Look("mono", LookFamily.MONO, ToneColor(saturation = -100)),
        Look("mono_bold", LookFamily.MONO, ToneColor(contrast = 50, highlights = -20, blackPoint = 25, saturation = -100), vignette = 20),
        Look("mono_soft", LookFamily.MONO, ToneColor(brightness = 15, contrast = -20, blackPoint = -30, saturation = -100)),
        Look("mono_film", LookFamily.MONO, ToneColor(contrast = 20, blackPoint = -15, saturation = -100), vignette = 30, grain = 45),
        Look("mono_dark", LookFamily.MONO, ToneColor(contrast = 30, saturation = -100, warmth = 60)),
    )

    private val byId = all.associateBy { it.id }

    fun byId(id: String): Look? = byId[id]

    fun apply(recipe: EditRecipe, look: Look, strength: Int, seed: () -> Long): EditRecipe {
        val grain = look.grain(strength)
        return recipe.copy(tone = look.tone(strength), finish = recipe.finish.copy(vignette = look.vignette(strength), grain = grain,
            grainSeed = if (grain > 0 && recipe.finish.grainSeed == 0L) seed() else recipe.finish.grainSeed))
    }

    fun base(recipe: EditRecipe): EditRecipe = recipe.copy(tone = ToneColor.IDENTITY, finish = recipe.finish.copy(vignette = 0, grain = 0))

    fun match(recipe: EditRecipe, recent: List<LookChoice> = emptyList()): LookChoice? =
        match(fields(recipe.tone, recipe.finish.vignette, recipe.finish.grain), ALL_FIELDS, recent)

    fun match(tone: ToneColor, recent: List<LookChoice> = emptyList()): LookChoice? = match(fields(tone, 0, 0), TONE_FIELDS, recent)

    private fun match(values: IntArray, fields: Int, recent: List<LookChoice>): LookChoice? {
        val known = recent.filter { it.strength in 0..FULL }
        known.firstOrNull { it.look.matches(values, it.strength, fields) }?.let { return it }
        if ((0 until fields).all { values[it] == 0 }) return LookChoice(NONE, FULL)
        for (look in known.map { it.look } + all) {
            val near = known.firstOrNull { it.look == look }?.strength ?: FULL
            var best = -1
            for (strength in 0..FULL) {
                if (look.matches(values, strength, fields) && (best < 0 || abs(strength - near) < abs(best - near))) best = strength
            }
            if (best >= 0) return LookChoice(look, best)
        }
        return null
    }

    internal fun fields(tone: ToneColor, vignette: Int, grain: Int) = intArrayOf(tone.exposure, tone.brightness, tone.contrast,
        tone.highlights, tone.shadows, tone.blackPoint, tone.saturation, tone.vibrance, tone.warmth, tone.tint, vignette, grain)

    internal fun range(index: Int): IntRange = if (index == ALL_FIELDS - 1) 0..EDIT_ADJUSTMENT_LIMIT
        else -EDIT_ADJUSTMENT_LIMIT..EDIT_ADJUSTMENT_LIMIT
}
