package idp.identity.domain

import idp.identity.application.ImportProblem
import idp.identity.application.UserImportReason
import idp.sharedkernel.domain.DomainRuleViolation

private const val EMAIL = "email"
private const val NAME = "name"
private const val GROUPS = "groups"
private const val GROUP_SEPARATOR = ';'
private const val MAX_GROUPS_PER_ROW = 50

/** The whole file is refused, and no row of it is looked at. */
internal class ImportRefused(
    val reason: UserImportReason,
) : Exception()

/** [number] is the row in a spreadsheet, the header being the first. Without a [problem] there is an [email]. */
internal class ImportRow(
    val number: Int,
    val email: Email?,
    val name: String? = null,
    val groups: List<String> = emptyList(),
    val problem: ImportProblem? = null,
)

/** What a file of users says by itself, before anybody compares it with the tenant. */
internal object ImportFile {
    const val MAX_ROWS = 10_000

    /** Rows, the header and as many empty lines again. */
    private const val MAX_RECORDS = 2 * MAX_ROWS + 1

    /** [checkedName] is the rule on the name of a user, and [indexOf] tells two spellings of one address apart from two addresses. */
    fun rows(
        bytes: ByteArray,
        checkedName: (String) -> String,
        indexOf: (Email) -> ByteArray,
    ): List<ImportRow> {
        val records = records(bytes)
        val columns = columns(records.first())
        val data = records.withIndex().drop(1).filter { (_, fields) -> fields.any(String::isNotBlank) }
        if (data.isEmpty()) throw ImportRefused(UserImportReason.EMPTY)
        if (data.size > MAX_ROWS) throw ImportRefused(UserImportReason.TOO_MANY_ROWS)
        val seen = HashSet<String>()
        return data.map { (index, fields) ->
            val row = row(index + 1, columns, fields, checkedName)
            val repeated = row.email != null && !seen.add(indexOf(row.email).toHexString())
            if (repeated && row.problem == null) ImportRow(row.number, row.email, problem = ImportProblem.REPEATED) else row
        }
    }

    private fun records(bytes: ByteArray): List<List<String>> =
        try {
            CsvFile.records(bytes, MAX_RECORDS).ifEmpty { throw ImportRefused(UserImportReason.EMPTY) }
        } catch (_: NotUtf8) {
            throw ImportRefused(UserImportReason.ENCODING)
        } catch (_: BrokenQuotes) {
            throw ImportRefused(UserImportReason.QUOTES)
        } catch (_: TooManyRecords) {
            throw ImportRefused(UserImportReason.TOO_MANY_ROWS)
        }

    /** An unknown column is refused and not ignored: whoever sends one, such as a role, expects it to do something. */
    private fun columns(header: List<String>): List<String> {
        val columns = header.map { it.trim().lowercase() }
        val known = columns.all { it == EMAIL || it == NAME || it == GROUPS }
        if (!known || EMAIL !in columns || columns.distinct().size != columns.size) throw ImportRefused(UserImportReason.HEADER)
        return columns
    }

    private fun row(
        number: Int,
        columns: List<String>,
        fields: List<String>,
        checkedName: (String) -> String,
    ): ImportRow {
        fun failed(problem: ImportProblem) = ImportRow(number, email = null, problem = problem)
        if (fields.drop(columns.size).any(String::isNotBlank)) return failed(ImportProblem.COLUMNS)

        fun value(column: String) = fields.getOrNull(columns.indexOf(column)).orEmpty().trim()
        val email = valid { Email.of(value(EMAIL)) } ?: return failed(ImportProblem.EMAIL)
        val name = value(NAME).ifEmpty { null }?.let { valid { checkedName(it) } ?: return failed(ImportProblem.NAME) }
        val groups = value(GROUPS).split(GROUP_SEPARATOR).map(String::trim).filter(String::isNotEmpty)
        if (groups.size > MAX_GROUPS_PER_ROW) return failed(ImportProblem.GROUPS)
        if (groups.any { valid { Group.ensureName(it) } == null }) return failed(ImportProblem.GROUPS)
        return ImportRow(number, email, name, groups.distinctBy(String::lowercase))
    }

    private fun <T> valid(block: () -> T): T? =
        try {
            block()
        } catch (_: DomainRuleViolation) {
            null
        }
}
