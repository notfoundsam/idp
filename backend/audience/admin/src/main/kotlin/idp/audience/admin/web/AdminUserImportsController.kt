package idp.audience.admin.web

import idp.audience.admin.application.command.CancelUserImport
import idp.audience.admin.application.command.StartUserImport
import idp.audience.admin.application.command.UploadUserImport
import idp.audience.admin.application.query.GetLatestUserImport
import idp.identity.application.UserImportReport
import idp.identity.application.UserImportView
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.time.Instant
import java.util.UUID

enum class ImportStatus {
    CHECKING,
    READY,
    APPLYING,
    DONE,
    REFUSED,
    CANCELLED,
}

enum class ImportReason {
    ENCODING,
    QUOTES,
    HEADER,
    EMPTY,
    TOO_MANY_ROWS,
    UNAVAILABLE,
    EXPIRED,
}

enum class ImportIssueKind {
    COLUMNS,
    EMAIL,
    USERNAME,
    NAME,
    GROUPS,
    REPEATED,
    LOGIN_CONFLICT,
    MANAGED_USER,
    USER_LIMIT,
    MANAGED_GROUP,
    GROUP_LIMIT,
}

data class UserImportIssueResponse(
    val row: Int,
    val problem: ImportIssueKind,
    val group: String?,
)

data class UserImportReportResponse(
    val rows: Int,
    val done: Int,
    val newUsers: Int,
    val newWithoutEmail: Int,
    val knownUsers: Int,
    val refused: Int,
    val overLimit: Int,
    val newGroups: Int,
    val groupNames: List<String>,
    val issueCount: Int,
    val issues: List<UserImportIssueResponse>,
)

data class UserImportResponse(
    val id: UUID,
    val status: ImportStatus,
    val reason: ImportReason?,
    val createdAt: Instant,
    val report: UserImportReportResponse?,
)

/** Null when the tenant had no import in the last 30 days. */
data class LatestUserImportResponse(
    val latest: UserImportResponse?,
)

private fun UserImportReport.response() =
    UserImportReportResponse(
        rows,
        done,
        newUsers,
        newWithoutEmail,
        knownUsers,
        refused,
        overLimit,
        newGroups,
        groupNames,
        issueCount,
        issues.map { UserImportIssueResponse(it.row, ImportIssueKind.valueOf(it.problem.name), it.group) },
    )

/** The names match one to one, as `AdminContractTest` proves. */
private fun UserImportView.response() =
    UserImportResponse(id, ImportStatus.valueOf(status.name), reason?.let { ImportReason.valueOf(it.name) }, createdAt, report?.response())

@RestController
@RequestMapping("/api/admin/user-imports")
class AdminUserImportsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @GetMapping
    fun latest() = LatestUserImportResponse(queries.ask(GetLatestUserImport())?.response())

    /** The file name of the form is never read. */
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun upload(
        @RequestPart("file") file: MultipartFile,
    ) = CreatedResponse(commands.dispatch(UploadUserImport(file.bytes)))

    @PostMapping("/{id}/confirmation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun start(
        @PathVariable id: UUID,
    ) = commands.dispatch(StartUserImport(id))

    @PostMapping("/{id}/cancellation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancel(
        @PathVariable id: UUID,
    ) = commands.dispatch(CancelUserImport(id))
}
