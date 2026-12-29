package idp.worker

import idp.sharedkernel.persistence.DatabaseLogin
import idp.worker.seed.APPROVE_LOCAL
import idp.worker.seed.LOCAL_OPERATORS
import idp.worker.seed.LOCAL_PRODUCT
import idp.worker.seed.REINVITE_LOCAL
import idp.worker.seed.runLocalApproval
import idp.worker.seed.runLocalOperators
import idp.worker.seed.runLocalProduct
import idp.worker.seed.runLocalReinvites
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Import
import kotlin.system.exitProcess

@SpringBootApplication
@Import(DatabaseLogin::class)
class WorkerApplication

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        APPROVE_LOCAL -> exitProcess(runLocalApproval(*args.drop(1).toTypedArray()))
        REINVITE_LOCAL -> exitProcess(runLocalReinvites(*args.drop(1).toTypedArray()))
        LOCAL_PRODUCT -> exitProcess(runLocalProduct(*args.drop(1).toTypedArray()))
        LOCAL_OPERATORS -> exitProcess(runLocalOperators(*args.drop(1).toTypedArray()))
    }
    runApplication<WorkerApplication>(*args)
}
