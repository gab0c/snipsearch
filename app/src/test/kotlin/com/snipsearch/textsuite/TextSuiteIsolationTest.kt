package com.snipsearch.textsuite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TextSuiteIsolationTest {
    @Test
    fun configuredRunnerRemainsTheFirstInstrumentationDeclaration() {
        val srcRoot = listOf(File("src"), File("app/src")).first { it.isDirectory }
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val document = factory.newDocumentBuilder().parse(File(srcRoot, "androidTest/AndroidManifest.xml"))
        val first = document.getElementsByTagName("instrumentation").item(0) as org.w3c.dom.Element
        assertEquals("AGP rewrites the first declaration to the configured runner",
            "com.snipsearch.textsuite.TextSuiteInstrumentation",
            first.getAttributeNS("http://schemas.android.com/apk/res/android", "name"))
    }

    @Test
    fun mainAndDebugSourceSetsContainNoTextSuiteReferences() {
        val candidates = listOf(File("src"), File("app/src"))
        val srcRoot = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src from cwd=${File(".").absolutePath}")

        val forbiddenTokens = listOf(
            "com.snipsearch.textsuite",
            "TextSuiteInstrumentation",
            "CookiePrivacyDeviceInstrumentation",
            "RestVisionDeviceInstrumentation",
            "FixtureCatalog",
        )
        val violations = mutableListOf<String>()
        for (sourceSet in listOf("main", "debug")) {
            val dir = File(srcRoot, sourceSet)
            if (!dir.exists()) continue
            dir.walkTopDown()
                .filter { it.isFile && it.extension in setOf("kt", "java", "xml", "txt", "json") }
                .forEach { file ->
                    val content = file.readText()
                    for (token in forbiddenTokens) {
                        if (content.contains(token)) {
                            violations += "${file.path} references forbidden token $token"
                        }
                    }
                }
        }
        assertTrue("Source isolation violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }
}
