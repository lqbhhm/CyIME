package com.kingzcheung.xime.ui.theme

import com.hihonor.uikit.transparency.api.HnWidgetSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HonorWindowBlurTest {

    @Test
    fun nonHonorDeviceReportsUnsupported() {
        HonorWindowBlur.resetCacheForTest()
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setBrand("google")
        val context = RuntimeEnvironment.getApplication()
        assertFalse(HonorWindowBlur.isSupported(context))
        assertFalse(HonorWindowBlur.usableFor(context))
    }

    @Test
    fun honorDeviceWithoutSystemResourceReportsUnsupported() {
        HonorWindowBlur.resetCacheForTest()
        ShadowBuild.setManufacturer("HONOR")
        ShadowBuild.setBrand("HONOR")
        val context = RuntimeEnvironment.getApplication()
        // Robolectric 测试环境不含 androidhnext 扩展包，应安全返回 false 而非抛异常
        assertFalse(HonorWindowBlur.isSupported(context))
        assertFalse(HonorWindowBlur.usableFor(context))
    }

    @Test
    fun widgetSizeMapsPanelsToBigAndOverlaysToSmall() {
        assertEquals(HnWidgetSize.BIG, HonorWindowBlur.widgetSizeForRole("keyboard"))
        assertEquals(HnWidgetSize.BIG, HonorWindowBlur.widgetSizeForRole("keyboard-left"))
        assertEquals(HnWidgetSize.BIG, HonorWindowBlur.widgetSizeForRole("keyboard-right"))
        assertEquals(HnWidgetSize.BIG, HonorWindowBlur.widgetSizeForRole("navigation"))
        assertEquals(HnWidgetSize.SMALL, HonorWindowBlur.widgetSizeForRole("hardware-toolbar"))
        assertEquals(HnWidgetSize.SMALL, HonorWindowBlur.widgetSizeForRole("hardware-candidates"))
        assertEquals(HnWidgetSize.SMALL, HonorWindowBlur.widgetSizeForRole("hardware-preedit"))
        assertEquals(HnWidgetSize.SMALL, HonorWindowBlur.widgetSizeForRole("preedit-bubble"))
        assertEquals(HnWidgetSize.SMALL, HonorWindowBlur.widgetSizeForRole("language-menu"))
    }

    @Test
    fun honorGlassBucketKeySeparatesFullLayouts() {
        val fullPage = com.kingzcheung.xime.keyboard.KeyboardPage.Main(com.kingzcheung.xime.keyboard.MainType.FULL)
        val t9 = honorGlassBucketKey(fullPage, com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.T9Pinyin, com.kingzcheung.xime.settings.LayoutKind.T9)
        val en = honorGlassBucketKey(fullPage, com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.English, com.kingzcheung.xime.settings.LayoutKind.T9)
        val zhQwerty = honorGlassBucketKey(fullPage, com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.Chinese, com.kingzcheung.xime.settings.LayoutKind.ALPHABETIC)
        val kana = honorGlassBucketKey(fullPage, com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.Chinese, com.kingzcheung.xime.settings.LayoutKind.KANA_KEYPAD)
        val num = honorGlassBucketKey(
            com.kingzcheung.xime.keyboard.KeyboardPage.Panel(
                com.kingzcheung.xime.keyboard.PanelType.NUMBER,
                com.kingzcheung.xime.keyboard.MainType.FULL,
            ),
            com.kingzcheung.xime.ui.keyboard.KeyboardLayoutState.Number,
            com.kingzcheung.xime.settings.LayoutKind.T9,
        )
        assertEquals(5, setOf(t9, en, zhQwerty, kana, num).size)
    }
}
