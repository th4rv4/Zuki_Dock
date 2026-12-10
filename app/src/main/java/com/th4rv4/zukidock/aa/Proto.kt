package com.th4rv4.zukidock.aa

import java.io.ByteArrayOutputStream

/**
 * Just enough protobuf for Android Auto's messages, without the protobuf library.
 * Field numbers are written next to every use, taken from the protocol's message definitions.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long): ProtoWriter {
        key(field, 0)
        rawVarint(value)
        return this
    }

    fun varint(field: Int, value: Int): ProtoWriter = varint(field, value.toLong())

    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1L else 0L)

    /** sint32: zigzag encoded. */
    fun sint(field: Int, value: Int): ProtoWriter = varint(field, ((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL)

    fun string(field: Int, value: String): ProtoWriter = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        key(field, 2)
        rawVarint(value.size.toLong())
        out.write(value)
        return this
    }

    fun message(field: Int, build: ProtoWriter.() -> Unit): ProtoWriter =
        bytes(field, ProtoWriter().apply(build).toByteArray())

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun key(field: Int, wireType: Int) = rawVarint(((field shl 3) or wireType).toLong())

    private fun rawVarint(v: Long) {
        var value = v
        while (true) {
            if (value and 0x7FL.inv() == 0L) {
                out.write(value.toInt())
                return
            }
            out.write(((value and 0x7F) or 0x80).toInt())
            value = value ushr 7
        }
    }
}

/** Reads the top-level fields of one message. Varints, 64/32-bit and length-delimited fields. */
class ProtoReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {

    /** Every varint field, last one wins, the way protobuf merges repeated scalars into singles. */
    val varints = HashMap<Int, Long>()
    val blobs = HashMap<Int, MutableList<ByteArray>>()

    init {
        while (pos < end) {
            val key = readVarint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> varints[field] = readVarint()
                1 -> pos += 8
                2 -> {
                    val len = readVarint().toInt()
                    if (len < 0 || pos + len > end) throw IllegalArgumentException("bad length $len")
                    blobs.getOrPut(field) { ArrayList() }.add(data.copyOfRange(pos, pos + len))
                    pos += len
                }
                5 -> pos += 4
                else -> throw IllegalArgumentException("unsupported wire type in key $key")
            }
        }
    }

    fun int(field: Int, default: Int = 0): Int = varints[field]?.toInt() ?: default
    fun long(field: Int, default: Long = 0): Long = varints[field] ?: default
    fun bool(field: Int): Boolean = (varints[field] ?: 0L) != 0L
    fun has(field: Int): Boolean = varints.containsKey(field) || blobs.containsKey(field)
    fun string(field: Int): String? = blobs[field]?.lastOrNull()?.toString(Charsets.UTF_8)

    /** sint32 decoded from zigzag. */
    fun sint(field: Int): Int {
        val raw = (varints[field] ?: 0L).toInt()
        return (raw ushr 1) xor -(raw and 1)
    }

    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (pos >= end) throw IllegalArgumentException("truncated varint")
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw IllegalArgumentException("varint too long")
        }
    }

    companion object {
        fun of(data: ByteArray, offset: Int, length: Int) = ProtoReader(data, offset, offset + length)
    }
}
