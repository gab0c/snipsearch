package com.snipsearch.ui.overlay

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class TextSearchPolicyTest {
    @Test fun blankQueryDoesNotProduceUrl() {
        assertNull(TextSearchPolicy.googleUrl("  "))
    }

    @Test fun googleSearchUrlEncodesSelectedText() {
        assertEquals("https://www.google.com/search?q=hello%20world", TextSearchPolicy.googleUrl("hello world"))
    }

    @Test fun embeddedPagesRequireExactApprovedHttpsOrigins() {
        for (url in listOf("https://www.google.com/search?q=hello", "https://consent.google.com/m", "https://accounts.google.com/", "https://www.google.com:443/")) {
            assertTrue(url, TextSearchPolicy.isEmbeddedPage(Uri.parse(url)))
        }
        for (url in listOf("http://www.google.com/", "https://www.google.com.evil.test/", "https://evil.test/", "https://www.google.com:8443/", "https://user@www.google.com/", "content://www.google.com/", "file:///screen.png", "https://evil.test\\@www.google.com/", "https://www.google.com%2eevil.test/", "https://www.google.com/\nnext")) {
            assertFalse(url, TextSearchPolicy.isEmbeddedPage(Uri.parse(url)))
        }
    }

    @Test fun searchModificationsTabsPaginationAndConsentStayEmbedded() {
        val urls = listOf(
            "https://www.google.com/search?q=modified+query",
            "https://www.google.com/search?q=modified&udm=2",
            "https://www.google.com/search?q=modified&start=10",
            "https://www.google.com/webhp",
            "https://sorry.google.com/sorry/index?continue=https://www.google.com/search%3Fq%3Dhi",
            "https://www.google.com/preferences",
            "https://www.google.com/search?q=a|b&bih=[1]#imgrc=x|y[2]",
            "https://www.google.com/amplifier",
            "https://www.google.com/mapsearch?q=trail",
        )
        for (url in urls) {
            val uri = Uri.parse(url)
            assertTrue(url, TextSearchPolicy.isEmbeddedPage(uri))
            assertNull(url, TextSearchPolicy.externalLinkTarget(uri))
        }
    }

    @Test fun directNonSearchEngineUrlsAreExternal() {
        val urls = listOf(
            "https://example.org/article",
            "http://example.org/page",
            "https://maps.google.com/maps?q=cafe",
            "https://www.youtube.com/watch?v=123",
            "https://example.org/docs/array[0]",
        )
        for (url in urls) {
            val uri = Uri.parse(url)
            assertFalse(url, TextSearchPolicy.isEmbeddedPage(uri))
            assertEquals(url, uri, TextSearchPolicy.externalLinkTarget(uri))
        }
    }

    @Test fun opaqueGoogleResultRedirectsAreRecognizedButNotEmbeddedOrExternal() {
        val redirectors = listOf(
            "https://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZwoBOmDCvpTL221chovx6r",
            "https://google.com/goto?url=CAESXw&gsessionid=abc",
            "https://www.google.com/url?sa=t&source=web&url=CAESXwHEIkXXWYP_cD2wNPU364VwLW3nzv3g",
        )
        for (url in redirectors) {
            val uri = Uri.parse(url)
            assertTrue(url, TextSearchPolicy.isGoogleRedirector(uri))
            assertFalse(url, TextSearchPolicy.isEmbeddedPage(uri))
            assertNull(url, TextSearchPolicy.externalLinkTarget(uri))
        }
        val others = listOf(
            "https://example.org/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZw",
            "http://www.google.com/goto?url=CAESXwHEIkXXCi7iJwrFLgwgU7J0GPZw",
            "https://www.google.com/url?q=https%3A%2F%2Fexample.org%2Farticle",
            "https://www.google.com/url?q=javascript:alert(1)",
            "https://www.google.com/url?q=search+term",
            "https://www.google.com/search?q=goto",
        )
        for (url in others) assertFalse(url, TextSearchPolicy.isGoogleRedirector(Uri.parse(url)))
    }

    @Test fun googleUrlWrappersUnwrapExternalTargetsAndKeepInternalTargetsEmbedded() {
        val mobile = Uri.parse("https://www.google.com/url?q=https%3A%2F%2Fexample.org%2Farticle&sa=U")
        assertFalse(TextSearchPolicy.isEmbeddedPage(mobile))
        assertEquals(Uri.parse("https://example.org/article"), TextSearchPolicy.externalLinkTarget(mobile))

        val desktopEmptyQ = Uri.parse("https://www.google.com/url?q=&url=https%3A%2F%2Fexample.org%2Fsearch%3Fq%3Da%2Bb")
        assertFalse(TextSearchPolicy.isEmbeddedPage(desktopEmptyQ))
        assertEquals(Uri.parse("https://example.org/search?q=a+b"), TextSearchPolicy.externalLinkTarget(desktopEmptyQ))

        val desktopWithQueryQ = Uri.parse("https://www.google.com/url?q=search+term&url=https%3A%2F%2Fexample.org%2Fdocs")
        assertFalse(TextSearchPolicy.isEmbeddedPage(desktopWithQueryQ))
        assertEquals(Uri.parse("https://example.org/docs"), TextSearchPolicy.externalLinkTarget(desktopWithQueryQ))

        val nested = Uri.parse(
            "https://www.google.com/url?q=" +
                Uri.encode("https://www.google.com/url?url=" + Uri.encode("https://example.org/deep?k=a+b")),
        )
        assertFalse(TextSearchPolicy.isEmbeddedPage(nested))
        assertEquals(Uri.parse("https://example.org/deep?k=a+b"), TextSearchPolicy.externalLinkTarget(nested))

        val internalTarget = Uri.parse("https://www.google.com/url?q=" + Uri.encode("https://www.google.com/search?q=next"))
        assertTrue(TextSearchPolicy.isEmbeddedPage(internalTarget))
        assertNull(TextSearchPolicy.externalLinkTarget(internalTarget))
    }

    @Test fun malformedOrDangerousGoogleUrlTargetsAreBlocked() {
        val nestedBad = Uri.parse(
            "https://www.google.com/url?q=" + Uri.encode("https://www.google.com/url?q=javascript:alert(1)"),
        )
        val depthFour = Uri.parse(
            "https://www.google.com/url?q=" + Uri.encode(
                "https://www.google.com/url?q=" + Uri.encode(
                    "https://www.google.com/url?q=" + Uri.encode(
                        "https://www.google.com/url?q=" + Uri.encode("https://example.org/"),
                    ),
                ),
            ),
        )
        val blocked = listOf(
            "https://www.google.com/url?q=javascript:alert(1)",
            "https://www.google.com/url?q=" + Uri.encode("intent://evil"),
            "https://www.google.com/url?q=" + Uri.encode("file:///etc/hosts"),
            nestedBad.toString(),
            "https://www.google.com/url?sa=U",
            "https://www.google.com/url?q=&url=",
            depthFour.toString(),
            "https://www.google.com/url?q=" + Uri.encode("https://user@evil.test/"),
            "https://user@evil.test/",
        )
        for (url in blocked) {
            val uri = Uri.parse(url)
            assertFalse(url, TextSearchPolicy.isEmbeddedPage(uri))
            assertNull(url, TextSearchPolicy.externalLinkTarget(uri))
        }
    }

    @Test fun normalizedGoogleUrlPathsAreHandledIdentically() {
        val variants = listOf(
            "https://www.google.com//url?q=https%3A%2F%2Fexample.org%2Fa",
            "https://www.google.com/./url?q=https%3A%2F%2Fexample.org%2Fa",
            "https://www.google.com/search/../url?q=https%3A%2F%2Fexample.org%2Fa",
            "https://www.google.com/URL?q=https%3A%2F%2Fexample.org%2Fa",
        )
        for (url in variants) {
            val uri = Uri.parse(url)
            assertFalse(url, TextSearchPolicy.isEmbeddedPage(uri))
            assertEquals(url, Uri.parse("https://example.org/a"), TextSearchPolicy.externalLinkTarget(uri))
        }
    }

    @Test fun googleAclkAmpAndMapsPathsClassifyCorrectly() {
        val aclkWithAdUrl = Uri.parse("https://www.google.com/aclk?sa=L&adurl=https%3A%2F%2Fshop.example.org%2Fitem%3Fa%3D1%2Bb")
        assertFalse(TextSearchPolicy.isEmbeddedPage(aclkWithAdUrl))
        assertEquals(Uri.parse("https://shop.example.org/item?a=1+b"), TextSearchPolicy.externalLinkTarget(aclkWithAdUrl))

        val aclkNoAdUrl = Uri.parse("https://www.google.com/aclk?sa=L&ai=abc")
        assertFalse(TextSearchPolicy.isEmbeddedPage(aclkNoAdUrl))
        assertEquals(aclkNoAdUrl, TextSearchPolicy.externalLinkTarget(aclkNoAdUrl))

        val aclkEmptyAdUrl = Uri.parse("https://www.google.com/aclk?sa=L&adurl=")
        assertFalse(TextSearchPolicy.isEmbeddedPage(aclkEmptyAdUrl))
        assertEquals(aclkEmptyAdUrl, TextSearchPolicy.externalLinkTarget(aclkEmptyAdUrl))

        val aclkBadAdUrl = Uri.parse("https://www.google.com/aclk?adurl=javascript:alert(1)")
        assertFalse(TextSearchPolicy.isEmbeddedPage(aclkBadAdUrl))
        assertNull(TextSearchPolicy.externalLinkTarget(aclkBadAdUrl))

        val amp = Uri.parse("https://www.google.com/amp/s/example.org/article")
        assertFalse(TextSearchPolicy.isEmbeddedPage(amp))
        assertEquals(amp, TextSearchPolicy.externalLinkTarget(amp))

        val maps = Uri.parse("https://www.google.com/maps/place/Cafe")
        assertFalse(TextSearchPolicy.isEmbeddedPage(maps))
        assertEquals(maps, TextSearchPolicy.externalLinkTarget(maps))
    }
}
