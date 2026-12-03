package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class EpubDataImageTest {
    @Test
    fun `读取冻结基线的base64及百分号PNG原字节`() {
        assertContentEquals(bytes(137, 80, 78, 71, 13, 10, 26, 10), decode("data:image/png;base64,iVBORw0KGgo="))
        assertContentEquals(bytes(137, 80, 78, 71, 13, 10), decode("data:image/png,%89PNG%0D%0A"))
        assertNull(decode("data:image/png;base64,%%%"))
        assertNull(decode("data:text/plain,hello"))
    }

    @Test
    fun `MIME前缀不白名单化且参数不改变二进制字节`() {
        assertContentEquals(bytes(0, 255), decode("data:IMAGE/PNG;charset=utf-16;x=;base64,AP8="))
        assertContentEquals("<svg/>".encodeToByteArray(), decode("data:image/svg+xml,%3Csvg/%3E"))
        assertContentEquals(bytes(120), decode("data:image/,x"))
        assertContentEquals(bytes(120), decode("data:image/png;=;a=b=c,x"))
        assertContentEquals(bytes(65, 65, 61, 61), decode("data:image/png;base64=1,AA=="))
        for (source in listOf("data:,x", "data:;base64,AA==", "data:image/png", "data:image/png/extra,x",
            "DATA:image/png,x", "data:image/png;;base64,AA==", "data:image/png;BASE64,AA==", "data:image/png;base64;x=1,AA==")) {
            assertNull(decode(source), source)
        }
    }

    @Test
    fun `MIME百分号解码保留原始斜杠校验与严格UTF8`() {
        for (mime in listOf("im%61ge/png", "%C4%B0MAGE/png", "image/%2f", "image/%E7%94%B2")) {
            assertContentEquals(bytes(120), decode("data:$mime,x"), mime)
        }
        for (mime in listOf("image%2fpng", "%C4%B1mage/png", "image/%FF", "image/%C0%80", "image/%ED%A0%80",
            "image/%F4%90%80%80", "image/%E7", "image/%", "image/甲")) {
            assertNull(decode("data:$mime,x"), mime)
        }
    }

    @Test
    fun `base64接受URLsafe百分号及合法省略padding`() {
        for (payload in listOf("++//", "--__", "%2B%2b%2F%2f")) {
            assertContentEquals(bytes(251, 239, 255), decode("data:image/png;base64,$payload"), payload)
        }
        for (payload in listOf("TQ==", "TQ", "%54%51%3d%3D")) {
            assertContentEquals(bytes(77), decode("data:image/png;base64,$payload"), payload)
        }
        assertContentEquals(bytes(77, 97), decode("data:image/png;base64,TWE"))
        assertContentEquals(bytes(0, 0, 0), decode("data:image/png;base64,AAAA"))
    }

    @Test
    fun `base64拒绝坏padding非零尾位及非法转义字母`() {
        for (payload in listOf("A", "AA=", "AAAA=", "A===", "=AAA", "AA=A", "AA==AA==", "AB==", "AAB=",
            "AB", "AAB", "AA A", "AA\nA", "%", "%25", "%xy", "%４１ＡA", "甲甲")) {
            assertNull(decode("data:image/png;base64,$payload"), payload)
        }
    }

    @Test
    fun `非base64百分号字节不做UTF8解码也不把加号当空格`() {
        assertContentEquals(bytes(255, 137, 43, 63, 35, 32), decode("data:image/png,%ff%89+?# "))
        assertContentEquals("%%xy%A".encodeToByteArray(), decode("data:image/png,%%xy%A"))
        assertContentEquals("%ＦＦ".encodeToByteArray(), decode("data:image/png,%ＦＦ"))
    }

    @Test
    fun `字面Unicode及未配对surrogate沿UriData编码为原字节`() {
        assertContentEquals(bytes(231, 148, 178, 240, 159, 152, 128), decode("data:image/png,甲😀"))
        assertContentEquals(bytes(237, 160, 128, 237, 160, 128), decode("data:image/png,\uD800\uD800"))
        assertContentEquals(bytes(237, 160, 128), decode("data:image/png,\uD800"))
        assertContentEquals(bytes(237, 176, 128), decode("data:image/png,\uDC00"))
    }

    @Test
    fun `按解码字节执行调用方上限且空载荷无需分配空间`() {
        for (source in listOf("data:image/png;base64,AP8=", "data:image/png,%00%ff")) {
            assertContentEquals(bytes(0, 255), decodeEpubDataImage(source, 2))
            assertNull(decodeEpubDataImage(source, 1))
        }
        assertContentEquals(bytes(231, 148, 178), decodeEpubDataImage("data:image/png,甲", 3))
        assertNull(decodeEpubDataImage("data:image/png,甲", 2))
        assertNull(decodeEpubDataImage("data:image/png;base64," + "A".repeat(100_000), 1))
        assertNull(decodeEpubDataImage("data:image/png," + "%00".repeat(100_000), 1))
        assertContentEquals(byteArrayOf(), decodeEpubDataImage("data:image/png,", 0))
        assertContentEquals(byteArrayOf(), decodeEpubDataImage("data:image/png;base64,", 0))
        assertContentEquals(bytes(120), decode("data:image/" + "x".repeat(100_000) + ",x"))
    }

    private fun decode(source: String): ByteArray? = decodeEpubDataImage(source, 32)
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
