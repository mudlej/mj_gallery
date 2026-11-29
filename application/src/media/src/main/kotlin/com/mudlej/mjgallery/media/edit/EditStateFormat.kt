package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

// Fields are only appended; readers skip unknown section tags and default missing fields.
object EditStateFormat {
    const val VERSION = 2
    private const val MAGIC = 0x4D4A4553

    fun encode(recipe: EditRecipe, extra: EditStateWriter.() -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.writeInt(MAGIC)
        data.writeShort(VERSION)
        val writer = EditStateWriter(data)
        EditStateSections.write(recipe, writer)
        writer.extra()
        data.flush()
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): EditStateRecord? = try {
        val buffer = ByteBuffer.wrap(bytes)
        if (buffer.int != MAGIC) null
        else if (buffer.short.toInt() and 0xffff != VERSION) null
        else {
            val sections = HashMap<Int, ByteArray>()
            var duplicate = false
            while (buffer.hasRemaining()) {
                val tag = buffer.short.toInt() and 0xffff
                val length = buffer.int
                if (length < 0 || length > buffer.remaining()) throw BufferUnderflowException()
                val payload = ByteArray(length).also { buffer.get(it) }
                if (sections.put(tag, payload) != null) duplicate = true
            }
            if (duplicate) null else EditStateSections.read(sections)?.let { EditStateRecord(it, sections) }
        }
    } catch (_: BufferUnderflowException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: IOException) {
        null
    }
}

object EditStateTags {
    const val CORE = 0x0001
    const val TONE = 0x0002
    const val VIDEO = 0x0003
    const val WARP = 0x0010
    const val DETAIL = 0x0011
    const val FINISH = 0x0012
    const val HIDES = 0x0020
    const val MARKS = 0x0021
    const val PATCHES = 0x0022
    const val EDITOR_FIRST = 0x0100
}

class EditStateWriter internal constructor(private val out: DataOutputStream) {
    fun section(tag: Int, body: EditFieldWriter.() -> Unit) {
        require(tag in 1..0xffff)
        val bytes = EditFieldWriter.bytes(body)
        out.writeShort(tag)
        out.writeInt(bytes.size)
        out.write(bytes)
    }
}

class EditFieldWriter private constructor(private val out: DataOutputStream) {
    fun int(value: Int) = out.writeInt(value)
    fun long(value: Long) = out.writeLong(value)
    fun float(value: Float) = out.writeFloat(value)
    fun byte(value: Int) = out.writeByte(value)
    fun bool(value: Boolean) = out.writeByte(if (value) 1 else 0)
    fun string(value: String) = out.writeUTF(value)
    fun raw(value: ByteArray) = out.write(value)

    fun <T> list(items: List<T>, item: EditFieldWriter.(T) -> Unit) {
        out.writeInt(items.size)
        items.forEach { value ->
            val bytes = bytes { item(value) }
            out.writeInt(bytes.size)
            out.write(bytes)
        }
    }

    internal companion object {
        fun bytes(body: EditFieldWriter.() -> Unit): ByteArray {
            val buffer = ByteArrayOutputStream()
            val data = DataOutputStream(buffer)
            EditFieldWriter(data).body()
            data.flush()
            return buffer.toByteArray()
        }
    }
}

class EditFieldReader internal constructor(private val buffer: ByteBuffer) {
    fun int(default: Int = 0): Int = if (buffer.remaining() >= 4) buffer.int else default
    fun long(default: Long = 0): Long = if (buffer.remaining() >= 8) buffer.long else default
    fun float(default: Float = 0f): Float = if (buffer.remaining() >= 4) buffer.float else default
    fun byte(default: Int = 0): Int = if (buffer.remaining() >= 1) buffer.get().toInt() and 0xff else default
    fun bool(default: Boolean = false): Boolean = when (byte(if (default) 1 else 0)) {
        0 -> false
        1 -> true
        else -> throw IllegalArgumentException()
    }

    fun string(default: String = ""): String {
        if (buffer.remaining() < 2) return default
        val length = buffer.getShort(buffer.position()).toInt() and 0xffff
        return DataInputStream(raw(2 + length).inputStream()).readUTF()
    }

    fun raw(count: Int): ByteArray {
        if (count > buffer.remaining()) throw BufferUnderflowException()
        return ByteArray(count).also { buffer.get(it) }
    }

    fun <T> list(item: EditFieldReader.() -> T): List<T> {
        if (!buffer.hasRemaining()) return emptyList()
        val count = buffer.int
        if (count < 0 || count > buffer.remaining() / 4) throw IllegalArgumentException()
        return List(count) {
            val length = buffer.int
            if (length < 0) throw IllegalArgumentException()
            of(raw(length)).item()
        }
    }

    internal companion object {
        fun of(bytes: ByteArray) = EditFieldReader(ByteBuffer.wrap(bytes))
    }
}

class EditStateRecord internal constructor(val recipe: EditRecipe, private val sections: Map<Int, ByteArray>) {
    fun <T> section(tag: Int, read: EditFieldReader.() -> T): T? = sections[tag]?.let { EditFieldReader.of(it).read() }
}
