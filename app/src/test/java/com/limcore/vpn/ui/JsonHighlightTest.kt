package com.limcore.vpn.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class JsonHighlightTest {
    private fun kinds(text: String) = jsonTokens(text).map { (start, end, kind) -> text.substring(start, end) to kind }

    @Test
    fun `keys, values and punctuation are told apart`() {
        assertEquals(
            listOf(
                "{" to JsonToken.PUNCTUATION,
                "\"port\"" to JsonToken.KEY,
                ":" to JsonToken.PUNCTUATION,
                "443" to JsonToken.NUMBER,
                "," to JsonToken.PUNCTUATION,
                "\"tag\"" to JsonToken.KEY,
                ":" to JsonToken.PUNCTUATION,
                "\"a\\\"b\"" to JsonToken.STRING,
                "," to JsonToken.PUNCTUATION,
                "\"on\"" to JsonToken.KEY,
                ":" to JsonToken.PUNCTUATION,
                "true" to JsonToken.LITERAL,
                "}" to JsonToken.PUNCTUATION,
            ),
            kinds("{\"port\": 443, \"tag\" : \"a\\\"b\", \"on\":true}"),
        )
    }

    @Test
    fun `half-typed text does not break the lexer`() {
        assertEquals(listOf("[" to JsonToken.PUNCTUATION, "\"unterminated" to JsonToken.STRING), kinds("[\"unterminated"))
        assertEquals(listOf("-1.5e3" to JsonToken.NUMBER), kinds("-1.5e3 foo"))
    }
}
