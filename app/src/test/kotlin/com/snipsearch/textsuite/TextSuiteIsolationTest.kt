package com.snipsearch.textsuite

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TextSuiteIsolationTest {
    @Test
    fun mainAndDebugSourceSetsContainNoTextSuiteReferences() {
        val candidates = listOf(File("src"), File("app/src"))
        val srcRoot = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src from cwd=${File(".").absolutePath}")

        val forbiddenTokens = listOf(
            "com.snipsearch.textsuite",
            "TextSuiteInstrumentation",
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
