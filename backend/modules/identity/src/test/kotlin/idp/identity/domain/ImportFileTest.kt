package idp.identity.domain

import idp.identity.application.ImportProblem
import idp.identity.application.UserImportReason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private const val HEADER = "email,name,groups\n"

private fun rows(bytes: ByteArray): List<ImportRow> =
    ImportFile.rows(
        bytes,
        checkedName = { name -> name.also { if (it == "!") throw InvalidGroup() } },
        emailIndex = { it.value.lowercase().toByteArray() },
        usernameIndex = { "u:${it.value.lowercase()}".toByteArray() },
    )

private fun rows(text: String) = rows(text.toByteArray())

private fun problemsOf(text: String) = rows(text).map { it.problem }

private fun refusalOf(text: String) = shouldThrow<ImportRefused> { rows(text) }.reason

class ImportFileTest :
    FunSpec({
        test("a row names a user, with a name and groups when the file has them") {
            val (ada, bob) = rows("${HEADER}ada@acme.test,Ada Lovelace,Sales; Staff ;;sales\n bob@acme.test ,,\n")

            ada.run { listOf(number, logins?.email?.value, name, groups, problem) } shouldBe
                listOf(2, "ada@acme.test", "Ada Lovelace", listOf("Sales", "Staff"), null)
            bob.run { listOf(number, logins?.email?.value) } shouldBe listOf(3, "bob@acme.test")
            bob.name.shouldBeNull()
            bob.groups.shouldBeEmpty()
        }

        test("what spreadsheets write is read: a byte order mark, any line ending, semicolons, quotes and columns in any order") {
            rows("\uFEFFEmail;Groups;Name\r\nada@acme.test;\"Sales;Staff\";\"Lovelace; \"\"Ada\"\"\r\nKing\"\r\n").single().run {
                listOf(logins?.email?.value, name, groups) shouldBe
                    listOf("ada@acme.test", "Lovelace; \"Ada\"\r\nKing", listOf("Sales", "Staff"))
            }
            rows("email\rada@acme.test\rbob@acme.test").map { it.logins?.email?.value } shouldBe listOf("ada@acme.test", "bob@acme.test")
            rows("name,email\nO\"Neil,oneil@acme.test\n").single().name shouldBe "O\"Neil"
        }

        test("an empty line counts as a row of the spreadsheet and as nothing else") {
            rows("${HEADER}\n,,\nada@acme.test").map { it.number } shouldBe listOf(4)
        }

        test("a row that says nothing usable is told apart from the others") {
            val found =
                rows(
                    HEADER +
                        "nobody,Ada,\n" +
                        "ada@acme.test,!,\n" +
                        "ada@acme.test,Ada,${"g".repeat(201)}\n" +
                        "ada@acme.test,Ada,${(1..51).joinToString(";")}\n" +
                        "ada@acme.test,Ada,Sales,Staff\n" +
                        "ada@acme.test,Ada,\n" +
                        "ADA@acme.test,Ada,\n",
                )

            found.map { it.problem } shouldBe
                listOf(
                    ImportProblem.EMAIL,
                    ImportProblem.NAME,
                    ImportProblem.GROUPS,
                    ImportProblem.GROUPS,
                    ImportProblem.COLUMNS,
                    null,
                    ImportProblem.REPEATED,
                )
        }

        test("a row names a user by an email, a username or both, and the username keeps its leading zeros") {
            val rows = rows("Username,email,name\n00123,,Ada\n,bob@acme.test,\n００４５６,carol@acme.test,\n")

            rows.map { it.logins?.run { username?.value to email?.value } } shouldBe
                listOf("00123" to null, null to "bob@acme.test", "00456" to "carol@acme.test")
            rows.map { it.indexes.size } shouldBe listOf(1, 1, 2)
            rows("username\n00123\n").map { it.logins?.username?.value } shouldBe listOf("00123")
        }

        test("a bad login is a problem of its own, also beside a good one, and so is a row without any") {
            problemsOf("email,username,name\nnobody,ada,\nada@acme.test,ada@acme.test,\n,-ada,\n,${"a".repeat(65)},\n,,Ada\n") shouldBe
                listOf(ImportProblem.EMAIL, ImportProblem.USERNAME, ImportProblem.USERNAME, ImportProblem.USERNAME, ImportProblem.EMAIL)
            problemsOf("username,name\n,Ada\n") shouldBe listOf(ImportProblem.USERNAME)
            rows("email,username\nnobody,ada\n").single().run { logins to indexes } shouldBe (null to emptyList())
        }

        test("a login counts once whatever its case, and a row left out takes none") {
            problemsOf("email,username\n,ada\n,ADA\nbob@acme.test,Ada\nbob@acme.test,bob\nBOB@acme.test,\n,0123\n,123\n") shouldBe
                listOf(null, ImportProblem.REPEATED, ImportProblem.REPEATED, null, ImportProblem.REPEATED, null, null)
        }

        test("a file nobody can read is refused as a whole, with the reason") {
            shouldThrow<ImportRefused> { rows(byteArrayOf(0x65, 0xE9.toByte(), 0x0A)) }.reason shouldBe UserImportReason.ENCODING
            refusalOf("$HEADER\"ada@acme.test,Ada") shouldBe UserImportReason.QUOTES
            refusalOf("$HEADER\"ada@acme.test\"x,Ada,") shouldBe UserImportReason.QUOTES
            refusalOf("ada@acme.test,Ada\n") shouldBe UserImportReason.HEADER
            refusalOf("email,role\nada@acme.test,TENANT_ADMIN\n") shouldBe UserImportReason.HEADER
            refusalOf("email,email\nada@acme.test,\n") shouldBe UserImportReason.HEADER
            refusalOf("name\nAda\n") shouldBe UserImportReason.HEADER
            refusalOf("username,username\nada,\n") shouldBe UserImportReason.HEADER
            refusalOf("user name\nada\n") shouldBe UserImportReason.HEADER
            refusalOf("") shouldBe UserImportReason.EMPTY
            refusalOf("$HEADER\n\n") shouldBe UserImportReason.EMPTY
        }

        test("a file has at most 10,000 rows, and empty lines do not get past the limit") {
            fun file(rows: Int) = "email\n" + (1..rows).joinToString("") { "user$it@acme.test\n" }

            rows(file(ImportFile.MAX_ROWS)).size shouldBe ImportFile.MAX_ROWS
            refusalOf(file(ImportFile.MAX_ROWS + 1)) shouldBe UserImportReason.TOO_MANY_ROWS
            refusalOf("email\n" + "\n".repeat(2_000_000)) shouldBe UserImportReason.TOO_MANY_ROWS
        }
    })
