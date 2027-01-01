package idp.identity.domain

import idp.identity.application.ImportProblem
import idp.identity.application.UserImportReason
import idp.sharedkernel.domain.DomainRuleViolation

private const val EMAIL = "email"
private const val USERNAME = "username"
private const val NAME = "name"
private const val GROUPS = "groups"
private const val GROUP_SEPARATOR = ';'
private const val MAX_GROUPS_PER_ROW = 50

/** The whole file is refused, and no row of it is looked at. */
internal class ImportRefused(
    val reason: UserImportReason,
) : Exception()

/** [number] is the row in a spreadsheet, the header being the first. There are [logins] and their indexes, or a [problem]. */
internal class ImportRow(
    val number: Int,
    val logins: Logins? = null,
    val emailIndex: ByteArray? = null,
    val usernameIndex: ByteArray? = null,
    val name: String? = null,
    val groups: List<String> = emptyList(),
    val problem: ImportProblem? = null,
) {
    val indexes: List<ByteArray> get() = listOfNotNull(emailIndex, usernameIndex)
}

/** What a file of users says by itself, before anybody compares it with the tenant. */
internal object ImportFile {
    const val MAX_ROWS = 10_000

    /** Rows, the header and as many empty lines again. */
    private const val MAX_RECORDS = 2 * MAX_ROWS + 1

    /** [checkedName] is the rule on the name of a user, and the indexes tell two spellings of one login apart from two logins. */
    fun rows(
        bytes: ByteArray,
        checkedName: (String) -> String,
        emailIndex: (Email) -> ByteArray,
        usernameIndex: (Username) -> ByteArray,
    ): List<ImportRow> {
        val records = records(bytes)
        val columns = columns(records.first())
        val data = records.withIndex().drop(1).filter { (_, fields) -> fields.any(String::isNotBlank) }
        if (data.isEmpty()) throw ImportRefused(UserImportReason.EMPTY)
        if (data.size > MAX_ROWS) throw ImportRefused(UserImportReason.TOO_MANY_ROWS)
        val seen = HashSet<String>()
        return data.map { (index, fields) ->
            val row = row(index + 1, columns, fields, checkedName, emailIndex, usernameIndex)
            val logins = row.indexes.map { it.toHexString() }
            if (logins.any(seen::contains)) {
                ImportRow(row.number, problem = ImportProblem.REPEATED)
            } else {
                row.also { seen += logins }
            }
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
        val known = columns.all { it == EMAIL || it == USERNAME || it == NAME || it == GROUPS }
        val login = EMAIL in columns || USERNAME in columns
        if (!known || !login || columns.distinct().size != columns.size) throw ImportRefused(UserImportReason.HEADER)
        return columns
    }

    private fun row(
        number: Int,
        columns: List<String>,
        fields: List<String>,
        checkedName: (String) -> String,
        emailIndex: (Email) -> ByteArray,
        usernameIndex: (Username) -> ByteArray,
    ): ImportRow {
        fun failed(problem: ImportProblem) = ImportRow(number, problem = problem)
        if (fields.drop(columns.size).any(String::isNotBlank)) return failed(ImportProblem.COLUMNS)

        fun value(column: String) = fields.getOrNull(columns.indexOf(column)).orEmpty().trim()

        fun given(column: String) = value(column).ifEmpty { null }
        val email = given(EMAIL)?.let { valid { Email.of(it) } ?: return failed(ImportProblem.EMAIL) }
        val username = given(USERNAME)?.let { valid { Username.of(it) } ?: return failed(ImportProblem.USERNAME) }
        if (email == null && username == null) return failed(if (EMAIL in columns) ImportProblem.EMAIL else ImportProblem.USERNAME)
        val name = given(NAME)?.let { valid { checkedName(it) } ?: return failed(ImportProblem.NAME) }
        val groups = value(GROUPS).split(GROUP_SEPARATOR).map(String::trim).filter(String::isNotEmpty)
        if (groups.size > MAX_GROUPS_PER_ROW) return failed(ImportProblem.GROUPS)
        if (groups.any { valid { Group.ensureName(it) } == null }) return failed(ImportProblem.GROUPS)
        return ImportRow(
            number,
            Logins(email, username),
            email?.let(emailIndex),
            username?.let(usernameIndex),
            name,
            groups.distinctBy(String::lowercase),
        )
    }

    private fun <T> valid(block: () -> T): T? =
        try {
            block()
        } catch (_: DomainRuleViolation) {
            null
        }
}
