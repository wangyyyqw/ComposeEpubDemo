package dev.composeepub.demo.layout

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AutoHyphenResourceTest {
    @Test
    fun `完整词表逐字节绑定冻结源码并随附完整原许可`() {
        val bytes = enUsHyphenationPatterns.encodeToByteArray()
        assertEquals(106326, bytes.size)
        assertEquals(11125, enUsHyphenationPatterns.count { it == '\n' })
        assertEquals("77c387232e013f96fbc1b94b37ad257b446bda5e9dbbc143c0736305e19b855f",
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        val license = assertNotNull(javaClass.getResourceAsStream("/hyphenation/LICENSE.txt")).use { it.readBytes().decodeToString() }
        for (credit in listOf("Copyright (c) 2011 Laszlo Nemeth", "Copyright 2007 TeX Users Group.",
            "Unlimited copying and redistribution", "version 2011-10-07", "NOT TO BE CHANGED IN ANY WAY")) {
            assertTrue(credit in license, credit)
        }
    }
}
