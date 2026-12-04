package com.socialvoid.app

import androidx.compose.ui.graphics.Color
import com.socialvoid.app.core.ui.components.MarkdownParser
import com.socialvoid.app.core.ui.components.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test fun `splits code blocks quotes and paragraphs`() {
        val blocks = MarkdownParser.blocks("hello\n```\nval x = 1\n```\n> quoted\n> more\nafter")
        assertEquals(MdBlock.Paragraph("hello"), blocks[0])
        assertEquals(MdBlock.Code("val x = 1"), blocks[1])
        assertEquals(MdBlock.Quote("quoted\nmore"), blocks[2])
        assertEquals(MdBlock.Paragraph("after"), blocks[3])
    }

    @Test fun `inline formatting removes markers but keeps raw html as text`() {
        val s = MarkdownParser.inline("**bold** and _it_ <script>alert(1)</script>", Color.Red, null, null)
        assertEquals("bold and it <script>alert(1)</script>", s.text)
    }

    @Test fun `math-like asterisks are not italic`() {
        assertEquals("2 * 3 * 4", MarkdownParser.inline("2 * 3 * 4", Color.Red, null, null).text)
    }

    @Test fun `only http and https links are allowed`() {
        assertTrue(MarkdownParser.isSafeUrl("https://example.com/a"))
        assertFalse(MarkdownParser.isSafeUrl("javascript:alert(1)"))
        assertFalse(MarkdownParser.isSafeUrl("file:///etc/passwd"))
        assertFalse(MarkdownParser.isSafeUrl("https://user:pw@example.com"))
    }

    @Test fun `unsafe markdown links stay literal`() {
        val s = MarkdownParser.inline("[click](javascript:alert(1))", Color.Red, null, null)
        assertTrue(s.text.contains("javascript:"))
    }

    @Test fun `plain strips formatting for previews`() {
        assertEquals("bold link", MarkdownParser.plain("**bold** [link](https://x.y)"))
    }
}
