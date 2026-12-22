package com.snipsearch.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CapturePrivacyRegressionTest {
    @Test
    fun manifestOptsIntoAssistContentAndDoesNotDeclareLocalNetworkOrForbiddenApis() {
        val manifest = file("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.INTERNET"))
        assertTrue(manifest.contains("android.permission.READ_ASSIST_STRUCTURE_SCREEN_CONTENT"))
        assertTrue(manifest.contains("android.permission.BIND_VOICE_INTERACTION"))
        assertTrue(manifest.contains("android:memtagMode=\"sync\""))
        assertTrue(manifest.contains("android.service.voice.VoiceInteractionService"))
        assertTrue(manifest.contains(".assistant.SnipVoiceInteractionSessionService"))
        assertTrue(manifest.contains(".assistant.SnipRecognitionServiceStub"))
        assertTrue(manifest.contains(".assistant.SnipQuickSettingsTileService"))
        assertTrue(manifest.contains(".assistant.TileCaptureActivity"))
        assertTrue(manifest.contains("android:exported=\"false\""))

        assertFalse(manifest.contains("ACCESS_LOCAL_NETWORK"))
        assertFalse(manifest.contains("BIND_ACCESSIBILITY_SERVICE"))
        assertFalse(manifest.contains("SYSTEM_ALERT_WINDOW"))
        assertFalse(manifest.contains("MediaProjection"))
        assertFalse(manifest.contains("FOREGROUND_SERVICE_MEDIA_PROJECTION"))
    }

    @Test
    fun interactionServiceOptsIntoAssistDataScreenshotsAndScreenContent() {
        val xml = file("src/main/res/xml/interaction_service.xml").readText()
        assertTrue(xml.contains("android:supportsAssist=\"true\""))
        assertTrue(xml.contains("android:usesAssistData=\"true\""))
        assertTrue(xml.contains("android:usesAssistScreenshots=\"true\""))
        assertTrue(xml.contains("android:usesAssistStructureScreenContent=\"true\""))
        assertTrue(xml.contains("com.snipsearch.assistant.SnipVoiceInteractionSessionService"))
        assertTrue(xml.contains("com.snipsearch.assistant.SnipRecognitionServiceStub"))
    }

    @Test
    fun userFacingCopyDoesNotClaimHomeLongPressOnGrapheneOs() {
        val strings = file("src/main/res/values/strings.xml").readText()
        assertFalse(strings.contains("GrapheneOS"))
        assertFalse(strings.contains("Home"))
        assertFalse(strings.contains("long-press"))
        assertFalse(strings.contains("long press"))
    }

    @Test
    fun productionSourcesDoNotPersistCapturesOrUseForbiddenCaptureApis() {
        val forbidden = listOf(
            "openFileOutput",
            "createTempFile",
            "FileOutputStream",
            "FileWriter",
            "RandomAccessFile",
            "filesDir",
            "cacheDir",
            "externalCacheDir",
            "getExternalFilesDir",
            "getExternalCacheDir",
            "openOrCreateDatabase",
            "AccessibilityService",
            "MediaProjection",
            "SYSTEM_ALERT_WINDOW",
            "ACCESS_LOCAL_NETWORK",
            "java.io.File",
        )
        // Language packs are the one exception: Mozilla's model files, never screen content (see below).
        val packs = file(PACKS).canonicalFile
        val sources = file("src/main/kotlin").walkTopDown()
            .filter { it.extension == "kt" && !it.canonicalFile.startsWith(packs) }
        val hits = sources.flatMap { source ->
            // The exception a ContentProvider throws for a missing item; it opens nothing.
            val text = source.readText().replace("java.io.FileNotFoundException", "")
            forbidden.filter { token -> text.contains(token) }.map { token -> "${source.path}:$token" }
        }.toList()
        assertTrue(hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun languagePacksNeverHandleScreenContent() {
        val sources = file(PACKS).walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())
        // Pack code downloads and stores model files. It must not see captures, OCR or extracted text.
        val forbidden = listOf(
            "Bitmap", "HardwareBuffer", "AssistStructure", "com.snipsearch.extraction", "com.snipsearch.ui",
            "com.snipsearch.assistant", "TranslationRequest", "TranslationResult", "ScreenTranslator", "OcrText",
        )
        val hits = sources.flatMap { source ->
            val text = source.readText()
            forbidden.filter(text::contains).map { "${source.path}:$it" }
        }
        assertTrue(hits.joinToString("\n"), hits.isEmpty())
    }

    /**
     * Stands in for CodeQL's java/android/websettings-allow-content-access, which codeql.yml excludes.
     * A new WebView belongs in this list only with a test that its settings are locked down.
     */
    @Test
    fun webViewsAreCreatedOnlyWhereContentAccessIsTurnedOff() {
        val root = file("src/main/kotlin/com/snipsearch")
        val sources = root.walkTopDown().filter { it.extension == "kt" }
            .associate { it.toRelativeString(root) to it.readText() }
        val created = sources.mapValues { (_, text) -> WEB_VIEW_CREATION.findAll(text).count() }.filterValues { it > 0 }
        assertEquals(
            mapOf(
                "search/GoogleTranslate.kt" to 1,
                "search/WebViewFormUploadBridge.kt" to 1,
                "ui/overlay/TextSearchPane.kt" to 1,
            ),
            created,
        )
        for (name in created.keys) {
            val text = sources.getValue(name)
            assertTrue(name, "UploadWebViewHardening.harden(" in text || "allowContentAccess = false" in text)
        }
        assertTrue("allowContentAccess = false" in sources.getValue("search/UploadWebViewHardening.kt"))
        val enabled = sources.filterValues(CONTENT_ACCESS_NOT_DISABLED::containsMatchIn).keys
        assertTrue(enabled.joinToString(), enabled.isEmpty())
    }

    @Test
    fun ocrHasNoNetworkOrIpcBoundaryAndRunsWithoutAnOcrService() {
        val root = file("src/main/kotlin/com/snipsearch/extraction/ocr").parentFile
        val ocrSources = File(root, "ocr").walkTopDown().filter { it.extension == "kt" }
        val forbidden = listOf("HttpsURLConnection", "HttpURLConnection", "Socket(", "WebView", "SharedMemory", "Binder")
        val hits = ocrSources.flatMap { source ->
            val text = source.readText()
            forbidden.filter(text::contains).map { "${source.path}:$it" }
        }.toList()
        assertTrue(hits.joinToString("\n"), hits.isEmpty())
        assertFalse(file("src/main/AndroidManifest.xml").readText().contains("OcrIsolatedService"))
        assertFalse(file("src/main/aidl").exists())
    }
}

// A constructor call, a subclass's superclass call or a constructor reference, but not createWebView().
private val WEB_VIEW_CREATION = Regex("""\bWebView\(|::WebView\b""")

// Any use of the setting, as a property or a setter call, other than turning it off.
private val CONTENT_ACCESS_NOT_DISABLED = Regex("""allowContentAccess\b(?!\s*=\s*false\b)""", RegexOption.IGNORE_CASE)

private const val PACKS = "src/main/kotlin/com/snipsearch/translation/packs"

private fun file(relative: String): File {
    val cwd = File("").absoluteFile
    val candidates = listOf(cwd, cwd.resolve("app"), cwd.parentFile)
    val root = candidates.first { it.resolve("src/main/AndroidManifest.xml").isFile }
    return root.resolve(relative)
}
