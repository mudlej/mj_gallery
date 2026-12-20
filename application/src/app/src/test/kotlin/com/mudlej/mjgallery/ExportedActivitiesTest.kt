package com.mudlej.mjgallery

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

class ExportedActivitiesTest {
    private data class ExportedFilter(
        val actions: List<String>,
        val categories: List<String>,
        val schemes: List<String>,
        val mimeTypes: List<String>,
    )

    private data class ExportedActivity(
        val name: String,
        val target: String?,
        val filters: List<ExportedFilter>,
    )

    @Test fun `the exported activities and their intent filters are exactly the expected set`() {
        val root = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(File("src/main/AndroidManifest.xml"))
            .documentElement
        val application = root.elementChildren().first { it.tagName == "application" }
        val exported = application.elementChildren()
            .filter { it.tagName == "activity" || it.tagName == "activity-alias" }
            .filter { it.android("exported") == "true" }
            .map { element ->
                ExportedActivity(
                    name = qualified(requireNotNull(element.android("name"))),
                    target = if (element.tagName == "activity-alias") {
                        qualified(requireNotNull(element.android("targetActivity")))
                    } else {
                        null
                    },
                    filters = element.elementChildren().filter { it.tagName == "intent-filter" }.map(::filter),
                )
            }
        assertEquals(EXPECTED, exported)
    }

    private fun filter(element: Element) = ExportedFilter(
        actions = element.elementChildren().filter { it.tagName == "action" }.mapNotNull { it.android("name") },
        categories = element.elementChildren().filter { it.tagName == "category" }.mapNotNull { it.android("name") },
        schemes = element.elementChildren().filter { it.tagName == "data" }.mapNotNull { it.android("scheme") },
        mimeTypes = element.elementChildren().filter { it.tagName == "data" }.mapNotNull { it.android("mimeType") },
    )

    private fun Element.elementChildren(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    private fun Element.android(name: String): String? =
        if (hasAttributeNS(ANDROID, name)) getAttributeNS(ANDROID, name) else null

    private fun qualified(name: String): String = when {
        name.startsWith(".") -> "$PACKAGE$name"
        '.' in name -> name
        else -> "$PACKAGE.$name"
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
        const val PACKAGE = "com.mudlej.mjgallery"
        val EXPECTED = listOf(
            ExportedActivity(
                name = "com.mudlej.mjgallery.PickMediaActivity",
                target = "com.mudlej.mjgallery.PickImageActivity",
                filters = listOf(
                    ExportedFilter(
                        actions = listOf("android.intent.action.GET_CONTENT"),
                        categories = listOf("android.intent.category.DEFAULT", "android.intent.category.OPENABLE"),
                        schemes = emptyList(),
                        mimeTypes = listOf("image/*", "video/*"),
                    ),
                    ExportedFilter(
                        actions = listOf("android.intent.action.PICK"),
                        categories = listOf("android.intent.category.DEFAULT"),
                        schemes = emptyList(),
                        mimeTypes = listOf("image/*", "video/*", "vnd.android.cursor.dir/image", "vnd.android.cursor.dir/video"),
                    ),
                ),
            ),
            ExportedActivity(
                name = "com.mudlej.mjgallery.EditIntentActivity",
                target = null,
                filters = listOf(
                    ExportedFilter(
                        actions = listOf("android.intent.action.EDIT"),
                        categories = listOf("android.intent.category.DEFAULT"),
                        schemes = listOf("content", "file"),
                        mimeTypes = listOf("image/*", "video/*"),
                    ),
                ),
            ),
            ExportedActivity(
                name = "com.mudlej.mjgallery.OpenIntentActivity",
                target = null,
                filters = listOf(
                    ExportedFilter(
                        actions = listOf("android.intent.action.VIEW"),
                        categories = listOf("android.intent.category.DEFAULT"),
                        schemes = listOf("content", "file"),
                        mimeTypes = listOf("image/*", "video/*"),
                    ),
                    ExportedFilter(
                        actions = listOf(
                            "android.provider.action.REVIEW",
                            "android.provider.action.REVIEW_SECURE",
                            "com.android.camera.action.REVIEW",
                        ),
                        categories = listOf("android.intent.category.DEFAULT"),
                        schemes = listOf("content"),
                        mimeTypes = listOf("image/*", "video/*"),
                    ),
                ),
            ),
            ExportedActivity(
                name = "com.mudlej.mjgallery.MainActivity",
                target = null,
                filters = listOf(
                    ExportedFilter(
                        actions = listOf("android.intent.action.MAIN"),
                        categories = listOf("android.intent.category.LAUNCHER"),
                        schemes = emptyList(),
                        mimeTypes = emptyList(),
                    ),
                    ExportedFilter(
                        actions = listOf("android.intent.action.MAIN"),
                        categories = listOf("android.intent.category.DEFAULT", "android.intent.category.APP_GALLERY"),
                        schemes = emptyList(),
                        mimeTypes = emptyList(),
                    ),
                ),
            ),
        )
    }
}
