package dev.composeepub.demo.ui

/** OpenType 中供 CSS font-size-adjust 使用的 x-height / em。 */
internal object BookFontMetrics {
    fun xHeightRatio(bytes: ByteArray): Float? {
        if (bytes.size < 12) return null
        val version = bytes.u32(0) ?: return null
        if (version == tag("ttcf") || version !in setOf(0x00010000L, tag("true"), tag("OTTO"))) return null
        val tables = bytes.u16(4) ?: return null
        var head = -1L
        var os2 = -1L
        for (index in 0 until tables) {
            val record = 12L + index * 16L
            if (record + 16 > bytes.size) return null
            val offset = bytes.u32(record.toInt() + 8) ?: return null
            when (bytes.u32(record.toInt())) {
                tag("head") -> head = offset
                tag("OS/2") -> os2 = offset
            }
        }
        if (head < 0 || os2 < 0 || head + 54 > bytes.size || os2 + 88 > bytes.size) return null
        val unitsPerEm = bytes.u16((head + 18).toInt()) ?: return null
        val os2Version = bytes.u16(os2.toInt()) ?: return null
        val xHeight = bytes.i16((os2 + 86).toInt()) ?: return null
        if (unitsPerEm == 0 || os2Version < 2 || xHeight <= 0 || xHeight > unitsPerEm) return null
        return xHeight.toFloat() / unitsPerEm
    }

    private fun tag(value: String): Long = value.encodeToByteArray().fold(0L) { result, byte ->
        (result shl 8) or (byte.toInt() and 0xff).toLong()
    }

    private fun ByteArray.u16(offset: Int): Int? =
        if (offset < 0 || offset + 2 > size) null else ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

    private fun ByteArray.i16(offset: Int): Int? = u16(offset)?.let { if (it and 0x8000 == 0) it else it - 0x10000 }

    private fun ByteArray.u32(offset: Int): Long? =
        if (offset < 0 || offset + 4 > size) null else
            ((this[offset].toLong() and 0xff) shl 24) or ((this[offset + 1].toLong() and 0xff) shl 16) or
                ((this[offset + 2].toLong() and 0xff) shl 8) or (this[offset + 3].toLong() and 0xff)
}
