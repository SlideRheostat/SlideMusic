package com.litemusic

import com.litemusic.ui.proportionalSecondaryColor
import com.litemusic.ui.relativeLuminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 歌单当前歌曲的次级文字主题色：沿用主题色，同时保持与歌名的相对亮度比例。 */
class ThemeAccentColorTest {

    @Test
    fun lightThemeSecondaryAccent_preservesBrightnessRatio() {
        val primary = 0xFFB3261E.toInt()
        val title = 0xFF1D1B20.toInt()
        val secondary = 0xFF49454F.toInt()
        val result = proportionalSecondaryColor(primary, title, secondary)
        val expected = relativeLuminance(primary) * relativeLuminance(secondary) /
            relativeLuminance(title)

        assertEquals(expected, relativeLuminance(result), 0.004)
        assertTrue(relativeLuminance(result) > relativeLuminance(primary))
    }

    @Test
    fun darkThemeSecondaryAccent_preservesBrightnessRatio() {
        val primary = 0xFFFFB4A8.toInt()
        val title = 0xFFE6E0E9.toInt()
        val secondary = 0xFFCAC4D0.toInt()
        val result = proportionalSecondaryColor(primary, title, secondary)
        val expected = relativeLuminance(primary) * relativeLuminance(secondary) /
            relativeLuminance(title)

        assertEquals(expected, relativeLuminance(result), 0.004)
        assertTrue(relativeLuminance(result) < relativeLuminance(primary))
    }

    @Test
    fun sameTitleAndSecondaryBrightness_keepsPrimaryUnchanged() {
        val primary = 0xFF336699.toInt()
        val text = 0xFF202124.toInt()

        assertEquals(primary, proportionalSecondaryColor(primary, text, text))
    }
}
