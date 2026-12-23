package dev.sebastiano.ciacola.core.fonts

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class BigEndianReader(private val bytes: ByteArray) {
    private val buffer: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

    fun u16(offset: Long): Int = buffer.getShort(offset.toInt()).toInt() and 0xFFFF
    fun i16(offset: Long): Int = buffer.getShort(offset.toInt()).toInt()
    fun u32(offset: Long): Long = buffer.getInt(offset.toInt()).toLong() and 0xFFFFFFFFL
    fun fixed1616(offset: Long): Float = buffer.getInt(offset.toInt()) / 65536f

    fun tag(offset: Long): String {
        val i = offset.toInt()
        val chars = CharArray(4) { k -> (bytes[i + k].toInt() and 0xFF).toChar() }
        return String(chars)
    }
}
