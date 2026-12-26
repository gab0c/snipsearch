package com.snipsearch.ui.overlay

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ProviderTextNavigationTest {
    private val ddg = ProviderTextNavigation.DUCKDUCKGO
    private val brave = ProviderTextNavigation.BRAVE

    private fun target(policy: ProviderTextNavigation, url: String) = policy.externalTarget(Uri.parse(url))?.toString()

    @Test fun resultPagesStayEmbeddedOnlyOnTheProvidersOwnOrigins() {
        assertTrue(ddg.isEmbedded(Uri.parse("https://duckduckgo.com/?q=synthetic")))
        assertTrue(brave.isEmbedded(Uri.parse("https://search.brave.com/search?q=synthetic")))
        assertFalse(ddg.isEmbedded(Uri.parse("https://example.com/?q=synthetic")))
        assertFalse(brave.isEmbedded(Uri.parse("https://brave.com.example/search?q=synthetic")))
    }

    @Test fun wrapperDestinationsKeepALiteralPlus() {
        // Percent-encoded and raw plus signs in the destination both stay plus signs.
        assertEquals("https://example.com/a+b?q=c+d",
            target(ddg, "https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa%2Bb%3Fq%3Dc%2Bd&rut=x"))
        assertEquals("https://example.com/a+b", target(ddg, "https://duckduckgo.com/l/?uddg=https://example.com/a+b"))
        assertEquals("https://example.com/x+y?z=1+2",
            target(brave, "https://search.brave.com/redirect?url=https%3A%2F%2Fexample.com%2Fx%2By%3Fz%3D1%2B2"))
        assertEquals("https://example.com/x+y", target(brave, "https://search.brave.com/redirect?url=https://example.com/x+y"))
    }

    @Test fun equivalentWrapperPathsAreRecognizedOnlyOnOwnedOrigins() {
        val destination = "uddg=https%3A%2F%2Fexample.com%2F"
        for (path in listOf("/l", "/l/", "//l/", "/%6C/", "/x/../l/", "/./l")) {
            for (origin in listOf("https://duckduckgo.com", "https://links.duckduckgo.com")) {
                assertEquals("$origin$path", "https://example.com/", target(ddg, "$origin$path?$destination"))
            }
        }
        for (path in listOf("/redirect", "/redirect/", "//redirect", "/%72edirect")) {
            assertEquals(path, "https://example.com/", target(brave, "https://search.brave.com$path?url=https%3A%2F%2Fexample.com%2F"))
        }
        // The same paths elsewhere are ordinary links: opened as clicked, never unwrapped.
        assertEquals("https://evil.example/l/?uddg=https%3A%2F%2Fexample.com%2F",
            target(ddg, "https://evil.example/l/?uddg=https%3A%2F%2Fexample.com%2F"))
        assertEquals("https://duckduckgo.com.evil.example/l/?uddg=x", target(ddg, "https://duckduckgo.com.evil.example/l/?uddg=x"))
    }

    @Test fun theAuthorityIsReadBeforeAnyQueryOrFragment() {
        // An at-sign or host-like text after the authority cannot change the host that opens.
        assertEquals("https://example.com#@evil.example",
            target(ddg, "https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%23%40evil.example"))
        assertEquals("https://example.com/?next=@evil.example",
            target(brave, "https://search.brave.com/redirect?url=https%3A%2F%2Fexample.com%2F%3Fnext%3D%40evil.example"))
        for (unsafe in listOf(
            "https://user@example.com/", "https://user:pw@example.com/", "https://example.com\\@evil.example/",
            "https://example.com%40evil.example/", "javascript:alert(1)", "intent://x#Intent;end", "content://x/y",
            "file:///sdcard/x", "https:///nohost", "https://exa mple.com/", "https://example.com:99999/",
        )) {
            assertNull(unsafe, target(ddg, "https://duckduckgo.com/l/?uddg=${Uri.encode(unsafe)}"))
            assertNull(unsafe, target(brave, "https://search.brave.com/redirect?url=${Uri.encode(unsafe)}"))
        }
    }

    @Test fun missingAmbiguousOrNestedDestinationsAreRefused() {
        assertNull(target(ddg, "https://duckduckgo.com/l/"))
        assertNull(target(ddg, "https://duckduckgo.com/l/?uddg="))
        assertNull(target(ddg, "https://duckduckgo.com/l/?uddg=https%3A%2F%2Fa.example%2F&uddg=https%3A%2F%2Fb.example%2F"))
        assertNull(target(ddg, "https://duckduckgo.com/l/?uddg=${Uri.encode("https://duckduckgo.com/l/?uddg=https://example.com/")}"))
        assertNull(target(brave, "https://search.brave.com/redirect?url=${Uri.encode("https://search.brave.com/redirect?url=https://example.com/")}"))
        // A direct outbound link on a result page opens as clicked.
        assertEquals("https://example.com/page", target(brave, "https://example.com/page"))
    }

    @Test fun loadFailureCopyIsProviderNeutral() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        for (message in listOf(
            com.snipsearch.R.string.overlay_search_unavailable, com.snipsearch.R.string.overlay_search_offline,
            com.snipsearch.R.string.overlay_search_offline_hint, com.snipsearch.R.string.overlay_search_unreachable,
            com.snipsearch.R.string.overlay_search_timeout, com.snipsearch.R.string.overlay_search_retry_hint,
        )) assertFalse(context.getString(message, "Engine").contains("Google"))
    }

    @Test fun safeBrowserPageAcceptsCurrentHttpAndHttpsPagesAndRejectsUnsafeOrOpaqueUrls() {
        assertEquals("https://search.brave.com/news?q=guide", safeBrowserPage("https://search.brave.com/news?q=guide", brave))
        assertEquals("http://example.org/page", safeBrowserPage("http://example.org/page", brave))
        assertNull(safeBrowserPage("https://search.brave.com/go/v1/opaqueToken", brave))
        assertNull(safeBrowserPage("https://www.google.com/goto?url=opaqueToken1234567890", ProviderTextNavigation.GOOGLE))
        assertNull(safeBrowserPage("https://user:pass@search.brave.com/news?q=guide", brave))
        assertNull(safeBrowserPage("javascript:alert(1)", brave))
        assertNull(safeBrowserPage("about:blank", brave))
        assertNull(safeBrowserPage("chrome-error://chromewebdata/", brave))
        assertNull(safeBrowserPage("", brave))
        assertNull(safeBrowserPage(null, brave))
    }

    @Test fun braveGoHopsAreOpaqueOnlyOnBraveAndNeverUnwrapped() {
        for (path in listOf("/go/v1/AfTs123", "/go/v2/x", "//go/v1/x", "/%67o/v1/x", "/x/../go/v1/x")) {
            val uri = Uri.parse("https://search.brave.com$path")
            assertTrue(path, brave.isOpaqueRedirect(uri))
            assertFalse(path, brave.isEmbedded(uri))
            assertNull(path, brave.externalTarget(uri))
        }
        assertFalse(brave.isOpaqueRedirect(Uri.parse("https://search.brave.com/golf")))
        assertTrue(brave.isEmbedded(Uri.parse("https://search.brave.com/golf")))
        assertFalse(brave.isOpaqueRedirect(Uri.parse("https://evil.example/go/v1/x")))
        assertFalse(ddg.isOpaqueRedirect(Uri.parse("https://duckduckgo.com/go/v1/x")))
        assertTrue(ddg.isEmbedded(Uri.parse("https://duckduckgo.com/go/v1/x")))
    }

    @Test fun bangQueriesAreDetectedOnlyForSupportedProvidersAndValidTokens() {
        val google = ProviderTextNavigation.GOOGLE
        val startpage = ProviderTextNavigation.STARTPAGE
        for (bang in listOf("cats !g", "!g cats", "!g", "cats !w2 dogs", "!1337x linux", "  !YT\tcats", "!c++ lambdas", "cats ! dogs", "! cats", "cats !")) {
            assertTrue("ddg: $bang", ddg.isBangQuery(bang))
            assertTrue("brave: $bang", brave.isBangQuery(bang))
            assertFalse("google: $bang", google.isBangQuery(bang))
            assertFalse("startpage: $bang", startpage.isBangQuery(bang))
        }
        for (nonBang in listOf("cats", "cats!", "", "   ")) {
            assertFalse("ddg: $nonBang", ddg.isBangQuery(nonBang))
            assertFalse("brave: $nonBang", brave.isBangQuery(nonBang))
        }
        // DuckDuckGo also redirects a bang attached to a word; Brave searches it as text.
        for (attached in listOf("example!g", "hello!world", "(!g)", "x!g y")) {
            assertTrue("ddg: $attached", ddg.isBangQuery(attached))
            assertFalse("brave: $attached", brave.isBangQuery(attached))
        }
        // DuckDuckGo also supports a leading backslash ("I'm Feeling Ducky") redirect.
        assertTrue(ddg.isBangQuery("\\cats"))
        assertTrue(ddg.isBangQuery("\\\\cats"))
        assertFalse(ddg.isBangQuery("\\"))
        assertFalse(ddg.isBangQuery("cats \\g"))
        assertFalse(brave.isBangQuery("\\cats"))
        assertFalse(brave.isBangQuery("\\\\cats"))
        assertFalse(google.isBangQuery("\\cats"))
    }

    @Test fun bangSearchUrlsMatchOnlyEmbeddedQueriesWithBangTokens() {
        assertTrue(ddg.isBangSearchUrl(Uri.parse("https://duckduckgo.com/?q=cats%20%21g")))
        assertTrue(ddg.isBangSearchUrl(Uri.parse("https://duckduckgo.com/?q=cats+!g&t=h_")))
        assertTrue(ddg.isBangSearchUrl(Uri.parse("https://duckduckgo.com/?q=%5Ccats")))
        assertTrue(ddg.isBangSearchUrl(Uri.parse("https://duckduckgo.com/?q=example%21g")))
        assertFalse(brave.isBangSearchUrl(Uri.parse("https://search.brave.com/search?q=example%2B%21g")))
        assertFalse(ddg.isBangSearchUrl(Uri.parse("https://duckduckgo.com/?q=cats")))
        assertFalse(ddg.isBangSearchUrl(Uri.parse("https://evil.example/?q=cats+!g")))
        assertFalse(ddg.isBangSearchUrl(Uri.parse("https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2F&q=!g")))
        assertTrue(brave.isBangSearchUrl(Uri.parse("https://search.brave.com/search?q=cats%20%21g")))
        assertTrue(brave.isBangSearchUrl(Uri.parse("https://search.brave.com/search?q=cats+!w")))
        assertFalse(brave.isBangSearchUrl(Uri.parse("https://search.brave.com/search?q=%5Ccats")))
        assertFalse(ProviderTextNavigation.GOOGLE.isBangSearchUrl(Uri.parse("https://www.google.com/search?q=cats%20%21g")))
    }
}
