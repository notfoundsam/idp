package idp.worker

import idp.worker.seed.APPROVE_LOCAL
import idp.worker.seed.runLocalApproval
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import kotlin.system.exitProcess

@SpringBootApplication
class WorkerApplication

fun main(args: Array<String>) {
    if (args.firstOrNull() == APPROVE_LOCAL) exitProcess(runLocalApproval(*args.drop(1).toTypedArray()))
    runApplication<WorkerApplication>(*args)
}
