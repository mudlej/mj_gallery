package com.mudlej.mjgallery.media.edit

internal class MarkedPreview {
    private var kept: IntArray? = null
    private var key: Any? = null
    private var marks: List<MarkItem> = emptyList()

    suspend fun appended(recipe: EditRecipe, finish: Boolean, picture: PixelSize, inputs: StageInputs, frame: StageFrame): IntArray? {
        val result = kept ?: return null
        if (recipe.marks.size <= marks.size || recipe.marks.subList(0, marks.size) != marks || key != base(recipe, finish)) return null
        if (result.size != frame.width * frame.height) return null
        val stage = MarksStage.create(recipe.copy(marks = recipe.marks.drop(marks.size)), picture, inputs) ?: return null
        runStages(listOf(stage), result, frame)
        marks = recipe.marks
        return result
    }

    fun keep(recipe: EditRecipe, finish: Boolean, result: IntArray) {
        if (recipe.marks.isEmpty()) {
            kept = null
            marks = emptyList()
            return
        }
        val target = kept?.takeIf { it.size == result.size } ?: IntArray(result.size)
        System.arraycopy(result, 0, target, 0, result.size)
        kept = target
        key = base(recipe, finish)
        marks = recipe.marks
    }

    private fun base(recipe: EditRecipe, finish: Boolean): Any = StillPipeline.key(recipe.copy(marks = emptyList()), finish)
}
