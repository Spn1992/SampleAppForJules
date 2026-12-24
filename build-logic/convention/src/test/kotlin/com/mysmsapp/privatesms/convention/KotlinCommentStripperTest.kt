package com.mysmsapp.privatesms.convention

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KotlinCommentStripperTest {
    @Test
    fun `strips line comments while preserving newlines and handling EOF`() {
        val source = "val a = 1 // first comment\nval b = 2 // second comment"
        assertEquals("val a = 1 \nval b = 2 ", KotlinCommentStripper.strip(source))
    }

    @Test
    fun `emits single space for single-line block comments to prevent token merging`() {
        assertEquals("fun foo()", KotlinCommentStripper.strip("fun/*comment*/foo()"))
        assertEquals("a b", KotlinCommentStripper.strip("a/* outer /* inner */ still outer */b"))
    }

    @Test
    fun `preserves exact newline count for multiline and nested block comments`() {
        val source =
            "val a = 1\n" +
                "/* line 2\n" +
                "   /* nested line 3\n" +
                "   */ line 4\n" +
                "*/\n" +
                "val b = 2"
        val stripped = KotlinCommentStripper.strip(source)

        assertEquals(source.count { it == '\n' }, stripped.count { it == '\n' })
        assertEquals("val a = 1\n\n\n\n\nval b = 2", stripped)
    }

    @Test
    fun `preserves double-quoted and triple-quoted strings containing comment markers`() {
        val source =
            """
            val url = "https://example.com /* not a comment */ \"quoted\" \\"
            val raw = ${"\"\"\""}
                // not a line comment
                /* not a block comment */
            ${"\"\"\""}
            """.trimIndent()

        assertEquals(source, KotlinCommentStripper.strip(source))
    }

    @Test
    fun `preserves single-quoted character literals including quotes commas and escapes`() {
        val source =
            "val q = '\"' // line comment after quote char\n" +
                "val c = ',' /* block comment */\n" +
                "val e = '\\''\n" +
                "val b = '\\\\'"

        val expected =
            "val q = '\"' \n" +
                "val c = ','  \n" +
                "val e = '\\''\n" +
                "val b = '\\\\'"

        assertEquals(expected, KotlinCommentStripper.strip(source))
    }

    @Test
    fun `skipLiteralIfAt handles all literal forms non-literals and out-of-bounds indices`() {
        val triple = "\"\"\"hello\"\"\" + 1"
        assertEquals(11, KotlinCommentStripper.skipLiteralIfAt(triple, 0))

        val doubleQuoted = "\"a\\\"b\" + 1"
        assertEquals(6, KotlinCommentStripper.skipLiteralIfAt(doubleQuoted, 0))

        val singleQuoted = "'\"' + ','"
        assertEquals(3, KotlinCommentStripper.skipLiteralIfAt(singleQuoted, 0))
        assertEquals(9, KotlinCommentStripper.skipLiteralIfAt(singleQuoted, 6))

        assertEquals(0, KotlinCommentStripper.skipLiteralIfAt("ident", 0))
        assertEquals(-1, KotlinCommentStripper.skipLiteralIfAt("abc", -1))
        assertEquals(3, KotlinCommentStripper.skipLiteralIfAt("abc", 3))
    }

    @Test
    fun `handles unterminated literals trailing escape backslashes and unterminated block comments safely`() {
        assertEquals("\"abc\\", KotlinCommentStripper.strip("\"abc\\"))
        assertEquals("'\\", KotlinCommentStripper.strip("'\\"))
        assertEquals("\"\"\"unterminated", KotlinCommentStripper.strip("\"\"\"unterminated"))
        assertEquals("val x = 1  ", KotlinCommentStripper.strip("val x = 1 /* unterminated"))
        assertEquals("val x = 1 \n", KotlinCommentStripper.strip("val x = 1 /*\nunterminated"))

        assertEquals(5, KotlinCommentStripper.skipLiteralIfAt("\"abc\\", 0))
        assertEquals(2, KotlinCommentStripper.skipLiteralIfAt("'\\", 0))
        assertEquals(6, KotlinCommentStripper.skipLiteralIfAt("\"\"\"abc", 0))
    }
}
