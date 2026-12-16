package com.focus.core

import java.io.ByteArrayOutputStream

internal fun u16(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

internal fun u32(b: ByteArray, off: Int): Long =
    (u16(b, off).toLong() shl 16) or u16(b, off + 2).toLong()

internal fun put16(b: ByteArray, off: Int, v: Int) {
    b[off] = ((v shr 8) and 0xFF).toByte()
    b[off + 1] = (v and 0xFF).toByte()
}

internal fun ByteArrayOutputStream.write16(v: Int) {
    write((v shr 8) and 0xFF)
    write(v and 0xFF)
}

internal fun ByteArrayOutputStream.write32(v: Long) {
    write16(((v shr 16) and 0xFFFF).toInt())
    write16((v and 0xFFFF).toInt())
}
