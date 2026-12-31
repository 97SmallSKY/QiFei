package com.example

import com.example.ai.AiTask
import com.example.ai.WebAiResponseParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidRegexTest {
    @Test fun parserLoadsAndAllStaticPatternsEscapeAndroidIcuDelimiters() {
        assertEquals("从边界推导", WebAiResponseParser.parse(
            AiTask.HINT, """{"hintText":"从边界推导"}"""
        ).getString("hintText"))

        // JVM 允许孤立的右括号。去掉转义字符、字符组和量词后，再检查 ICU 保留符号。
        val literal = Regex("""\bRegex\s*\(\s*(?:"{3}([\s\S]*?)"{3}|"((?:\\.|[^"\\])*)")""")
        val validToken = Regex("""\\.|\[(?:\\.|[^\]\\])*\]|\{\d+(?:,\d*)?\}""")
        val problems = mutableListOf<String>()
        val root = File("src/main/java")
        var scanned = 0
        for (file in root.walkTopDown().filter { it.extension == "kt" }) {
            val source = file.readText()
            for (match in literal.findAll(source)) {
                val pattern = match.groups[1]?.value ?: match.groupValues[2]
                    .replace("\\\\", "\\").replace("\\\"", "\"").replace("\\n", "\n").replace("\\t", "\t")
                Regex(pattern)
                scanned++
                if (pattern.replace(validToken, "").any { it in "{}]" }) {
                    val line = source.take(match.range.first).count { it == '\n' } + 1
                    problems += "$file:$line $pattern"
                }
            }
        }
        assertTrue("没有扫描到生产正则", scanned > 0)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
