package com.limcore.vpn.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

data class JsonColors(
    val key: Color,
    val string: Color,
    val number: Color,
    val literal: Color,
    val punctuation: Color,
)

/** Kinds of JSON tokens the editor colors. */
enum class JsonToken { KEY, STRING, NUMBER, LITERAL, PUNCTUATION }

/**
 * Splits (possibly invalid, half-typed) JSON into colored ranges. Whitespace and
 * unknown characters get no range. A string is a key when a ':' follows it.
 */
fun jsonTokens(text: String): List<Triple<Int, Int, JsonToken>> {
    val tokens = ArrayList<Triple<Int, Int, JsonToken>>()
    var i = 0
    val n = text.length
    while (i < n) {
        val c = text[i]
        when {
            c == '"' -> {
                val start = i
                i++
                while (i < n && text[i] != '"' && text[i] != '\n') {
                    if (text[i] == '\\') i++
                    i++
                }
                if (i < n && text[i] == '"') i++
                var j = i
                while (j < n && (text[j] == ' ' || text[j] == '\t' || text[j] == '\r' || text[j] == '\n')) j++
                val kind = if (j < n && text[j] == ':') JsonToken.KEY else JsonToken.STRING
                tokens += Triple(start, i.coerceAtMost(n), kind)
            }
            c == '-' || c.isDigit() -> {
                val start = i
                i++
                while (i < n && (text[i].isDigit() || text[i] in ".eE+-")) i++
                tokens += Triple(start, i, JsonToken.NUMBER)
            }
            c.isLetter() -> {
                val start = i
                while (i < n && text[i].isLetter()) i++
                val word = text.substring(start, i)
                if (word == "true" || word == "false" || word == "null") tokens += Triple(start, i, JsonToken.LITERAL)
            }
            c in "{}[]:," -> {
                tokens += Triple(i, i + 1, JsonToken.PUNCTUATION)
                i++
            }
            else -> i++
        }
    }
    return tokens
}

fun highlightJson(text: String, colors: JsonColors): AnnotatedString = buildAnnotatedString {
    append(text)
    // Very large configs stay plain: coloring them on every keystroke would lag.
    if (text.length > MAX_HIGHLIGHTED) return@buildAnnotatedString
    for ((start, end, kind) in jsonTokens(text)) {
        val color = when (kind) {
            JsonToken.KEY -> colors.key
            JsonToken.STRING -> colors.string
            JsonToken.NUMBER -> colors.number
            JsonToken.LITERAL -> colors.literal
            JsonToken.PUNCTUATION -> colors.punctuation
        }
        addStyle(SpanStyle(color = color), start, end)
    }
}

private const val MAX_HIGHLIGHTED = 400_000

class JsonVisualTransformation(private val colors: JsonColors) : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(highlightJson(text.text, colors), OffsetMapping.Identity)

    override fun equals(other: Any?) = other is JsonVisualTransformation && other.colors == colors

    override fun hashCode() = colors.hashCode()
}
