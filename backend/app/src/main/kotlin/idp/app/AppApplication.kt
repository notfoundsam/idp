package idp.app

import idp.sharedkernel.persistence.DatabaseLogin
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Import

@SpringBootApplication
@Import(DatabaseLogin::class)
class AppApplication

fun main(args: Array<String>) {
    runApplication<AppApplication>(*args)
}
