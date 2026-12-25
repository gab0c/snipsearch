package com.snipsearch.ui.settings

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.snipsearch.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HelpAndAboutTest {
    @Test fun thePracticeCodeScansToItsLink() {
        val modules = qrModules(PRACTICE_LINK)
        val cell = 8
        val side = modules.width * cell
        val pixels = IntArray(side * side) { i -> if (modules[i % side / cell, i / side / cell]) 0xFF000000.toInt() else -1 }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        assertEquals(PRACTICE_LINK, QRCodeReader().decode(bitmap).text)
    }

    @Test fun everyBundledLicenseReads() {
        val context = RuntimeEnvironment.getApplication()
        for (license in License.entries) {
            val paragraphs = license.paragraphs(context)
            assertTrue(license.name, paragraphs.isNotEmpty() && paragraphs.none { it.isBlank() })
        }
        assertTrue(License.Translation.paragraphs(context).any { "Mozilla Public License 2.0" in it })
        assertTrue(License.OnnxRuntime.paragraphs(context).first() == "MIT License")
    }

    @Test fun wrappedLinesJoinAndShortLinesStay() {
        val wrapped = "This line is long enough that it was wrapped by hand in the file,"
        assertEquals(
            listOf("Title", "$wrapped and this ends it.", "Next paragraph"),
            reflow("  Title\n\n$wrapped\n  and this ends it.\nNext paragraph\n"),
        )
    }

    @Test fun buildsAreNamedForWhatTheyAre() {
        assertEquals(
            listOf(R.string.about_build_release, R.string.about_build_dogfood, R.string.about_build_debug),
            listOf("release", "dogfood", "debug").map(::buildLabel),
        )
    }
}
