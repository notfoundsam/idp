package idp.identity.domain

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

private const val BYTE_ORDER_MARK = '\uFEFF'
private const val QUOTE = '"'
private const val COMMA = ','

/** What a spreadsheet writes where the comma marks decimals. */
private const val SEMICOLON = ';'

internal class NotUtf8 : Exception()

internal class BrokenQuotes : Exception()

internal class TooManyRecords : Exception()

/**
 * The records of a CSV file as RFC 4180 describes them, in UTF-8. The first record is the header, and the separator is the one it uses.
 * An empty line is a record with one empty field, so the index of a record is its row in a spreadsheet.
 */
internal object CsvFile {
    /** Empty lines count towards [limit] too: a file of nothing else would take a hundred times its size in memory. */
    fun records(
        bytes: ByteArray,
        limit: Int,
    ): List<List<String>> {
        val text = decode(bytes).removePrefix(BYTE_ORDER_MARK.toString())
        val header = text.takeWhile { it != '\n' && it != '\r' }
        return Reader(text, if (COMMA !in header && SEMICOLON in header) SEMICOLON else COMMA).records(limit)
    }

    private fun decode(bytes: ByteArray): String =
        try {
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            throw NotUtf8()
        }

    private class Reader(
        private val text: String,
        private val separator: Char,
    ) {
        private var at = 0

        fun records(limit: Int): List<List<String>> =
            buildList {
                while (at < text.length) {
                    if (size == limit) throw TooManyRecords()
                    add(record())
                }
            }

        private fun record(): List<String> =
            buildList {
                while (true) {
                    add(field())
                    if (at >= text.length || !endsField()) break
                }
            }

        /** Moves past the character after a field. True when another field follows it in the same record. */
        private fun endsField(): Boolean {
            val end = text[at++]
            if (end == '\r' && at < text.length && text[at] == '\n') at++
            return end == separator
        }

        private fun field(): String = if (at < text.length && text[at] == QUOTE) quoted() else plain()

        private fun plain(): String {
            val start = at
            while (at < text.length && !ends(text[at])) at++
            return text.substring(start, at)
        }

        private fun quoted(): String {
            at++
            val value = StringBuilder()
            while (true) {
                if (at >= text.length) throw BrokenQuotes()
                val next = text[at++]
                if (next != QUOTE) {
                    value.append(next)
                } else if (at < text.length && text[at] == QUOTE) {
                    value.append(QUOTE)
                    at++
                } else {
                    break
                }
            }
            if (at < text.length && !ends(text[at])) throw BrokenQuotes()
            return value.toString()
        }

        private fun ends(char: Char) = char == separator || char == '\n' || char == '\r'
    }
}
