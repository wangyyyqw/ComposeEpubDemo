package dev.composeepub.demo

import android.view.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReaderDeviceControlsTest {
    @Test
    fun `Android音量上键后退下键前进其他按键不映射`() {
        assertEquals(-1, readerVolumePageDirection(KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals(1, readerVolumePageDirection(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertNull(readerVolumePageDirection(KeyEvent.KEYCODE_A))
    }
}
