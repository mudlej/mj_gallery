package com.mudlej.mjgallery.media.privacy

internal object HdrXmp {
    private val namespaces = mapOf(
        "xmlns:x" to "adobe:ns:meta/",
        "xmlns:rdf" to "http://www.w3.org/1999/02/22-rdf-syntax-ns#",
        "xmlns:hdrgm" to "http://ns.adobe.com/hdr-gain-map/1.0/",
    )
    private val containerNamespaces = mapOf(
        "xmlns:Container" to "http://ns.google.com/photos/1.0/container/",
        "xmlns:Item" to "http://ns.google.com/photos/1.0/container/item/",
    )
    private val frame = setOf("x:xmpmeta", "rdf:RDF", "rdf:Description")
    private val values = setOf("hdrgm:GainMapMin", "hdrgm:GainMapMax", "hdrgm:Gamma", "hdrgm:OffsetSDR", "hdrgm:OffsetHDR",
        "hdrgm:HDRCapacityMin", "hdrgm:HDRCapacityMax")
    private val number = Regex("-?[0-9]+(\\.[0-9]+)?([eE][-+]?[0-9]+)?")
    private val toolkit = Regex("[A-Za-z0-9 .\\-]{1,64}")
    private val packetStart = Regex("<\\?xpacket begin=\"(\\u00EF\\u00BB\\u00BF|\\uFEFF)?\" id=\"W5M0MpCehiHzreSzNTczkc9d\"\\?>")
    private val packetEnd = Regex("<\\?xpacket end=\"[rw]\"\\?>")

    private class Element(val name: String, val attributes: Map<String, String>, val parent: Element?) {
        var text = false
    }

    fun container(xmp: String, mapLength: Long?): Boolean {
        val semantics = mutableListOf<String>()
        var version = false
        val accepted = walk(xmp, frame + setOf("Container:Directory", "rdf:Seq", "rdf:li", "Container:Item")) { element ->
            element.attributes.all { (name, value) ->
                when (name) {
                    in namespaces -> namespaces[name] == value
                    in containerNamespaces -> containerNamespaces[name] == value
                    "x:xmptk" -> element.name == "x:xmpmeta" && toolkit.matches(value)
                    "rdf:about" -> value.isEmpty()
                    "rdf:parseType" -> element.name == "rdf:li" && value == "Resource"
                    "hdrgm:Version" -> element.name == "rdf:Description" && value == "1.0" && !version.also { version = true }
                    "Item:Semantic" -> element.name == "Container:Item" && semantics.add(value)
                    "Item:Mime" -> element.name == "Container:Item" && value == "image/jpeg"
                    "Item:Length" -> element.name == "Container:Item" && element.attributes["Item:Semantic"] == "GainMap" &&
                        value.all(Char::isDigit) && value.isNotEmpty() && (mapLength == null || value.toLongOrNull() == mapLength)
                    else -> false
                }
            } && !element.text && nested(element)
        }
        return accepted && version && semantics == listOf("Primary", "GainMap")
    }

    fun gainMap(xmp: String): Boolean {
        var version = false
        val seen = mutableSetOf<String>()
        val accepted = walk(xmp, frame + values + setOf("hdrgm:BaseRenditionIsHDR", "rdf:Seq", "rdf:li")) { element ->
            val attributes = element.attributes.all { (name, value) ->
                when (name) {
                    in namespaces -> namespaces[name] == value
                    "x:xmptk" -> element.name == "x:xmpmeta" && toolkit.matches(value)
                    "rdf:about" -> value.isEmpty()
                    "hdrgm:Version" -> element.name == "rdf:Description" && value == "1.0" && !version.also { version = true }
                    "hdrgm:BaseRenditionIsHDR" -> element.name == "rdf:Description" && (value == "True" || value == "False") && seen.add(name)
                    in values -> element.name == "rdf:Description" && number.matches(value) && seen.add(name)
                    else -> false
                }
            } && (element.name !in values && element.name != "hdrgm:BaseRenditionIsHDR" || seen.add(element.name))
            val placed = when (element.name) {
                "rdf:Seq" -> element.parent?.name in values
                "rdf:li" -> element.parent?.name == "rdf:Seq"
                in values, "hdrgm:BaseRenditionIsHDR" -> element.parent?.name == "rdf:Description"
                else -> nested(element)
            }
            attributes && placed && (!element.text || element.name == "rdf:li" || element.name in values ||
                element.name == "hdrgm:BaseRenditionIsHDR")
        }
        return accepted && version
    }

    private fun nested(element: Element): Boolean = when (element.name) {
        "x:xmpmeta" -> element.parent == null
        "rdf:RDF" -> element.parent?.name == "x:xmpmeta"
        "rdf:Description" -> element.parent?.name == "rdf:RDF"
        "Container:Directory" -> element.parent?.name == "rdf:Description"
        "rdf:Seq" -> element.parent?.name == "Container:Directory"
        "rdf:li" -> element.parent?.name == "rdf:Seq"
        "Container:Item" -> element.parent?.name == "rdf:li"
        else -> false
    }

    private fun walk(xmp: String, names: Set<String>, check: (Element) -> Boolean): Boolean {
        val text = xmp.trimEnd { it.isWhitespace() || it == '\u0000' }
        var at = 0
        var stack: Element? = null
        var roots = 0
        var packet = 0
        fun close(element: Element): Boolean = check(element).also { stack = element.parent }
        while (at < text.length) {
            val next = text.indexOf('<', at)
            val content = text.substring(at, if (next < 0) text.length else next)
            if (content.isNotBlank()) {
                val current = stack ?: return false
                val value = content.trim()
                if (!number.matches(value) && value != "True" && value != "False") return false
                if (current.text) return false
                current.text = true
            }
            if (next < 0) break
            if (text.startsWith("<?", next)) {
                val end = text.indexOf("?>", next)
                if (end < 0 || stack != null) return false
                val instruction = text.substring(next, end + 2)
                when {
                    packet == 0 && roots == 0 && packetStart.matches(instruction) -> packet = 1
                    packet == 1 && roots == 1 && packetEnd.matches(instruction) -> packet = 2
                    else -> return false
                }
                at = end + 2
                continue
            }
            val end = text.indexOf('>', next)
            if (end < 0) return false
            val tag = text.substring(next + 1, end)
            at = end + 1
            if (tag.startsWith("/")) {
                val current = stack ?: return false
                if (tag.substring(1).trim() != current.name || !close(current)) return false
                continue
            }
            val selfClosing = tag.endsWith("/")
            val body = if (selfClosing) tag.dropLast(1) else tag
            val element = parse(body, stack) ?: return false
            if (element.name !in names) return false
            if (element.parent == null && ++roots > 1) return false
            stack = element
            if (selfClosing && !close(element)) return false
        }
        return stack == null && roots == 1 && packet != 1
    }

    private fun parse(body: String, parent: Element?): Element? {
        var at = 0
        fun skip() { while (at < body.length && body[at].isWhitespace()) at++ }
        fun name(): String {
            val start = at
            while (at < body.length && (body[at].isLetterOrDigit() || body[at] in ":_.-")) at++
            return body.substring(start, at)
        }
        val elementName = name()
        if (elementName.isEmpty()) return null
        val attributes = linkedMapOf<String, String>()
        while (true) {
            val before = at
            skip()
            if (at >= body.length) break
            if (at == before) return null
            val attribute = name()
            if (attribute.isEmpty() || at >= body.length || body[at] != '=') return null
            at++
            if (at >= body.length || body[at] != '"') return null
            val close = body.indexOf('"', at + 1)
            if (close < 0) return null
            val value = body.substring(at + 1, close)
            if (value.any { it == '&' || it == '<' } || attributes.put(attribute, value) != null) return null
            at = close + 1
        }
        return Element(elementName, attributes, parent)
    }
}
