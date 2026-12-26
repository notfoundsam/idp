package idp.ops

import idp.ops.cli.CLI_COMMAND
import idp.ops.cli.runCli
import idp.sharedkernel.persistence.DatabaseLogin
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Import
import kotlin.system.exitProcess

@SpringBootApplication
@Import(DatabaseLogin::class)
class OpsApplication

fun main(args: Array<String>) {
    if (args.firstOrNull() == CLI_COMMAND) exitProcess(runCli(args.drop(1)))
    runApplication<OpsApplication>(*args)
}
