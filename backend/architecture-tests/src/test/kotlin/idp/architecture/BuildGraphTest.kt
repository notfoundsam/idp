package idp.architecture

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.io.File

class BuildGraphTest :
    StringSpec({
        fun dependenciesOf(module: String): Set<String> =
            Regex("""project\("(:[^"]+)"\)""")
                .findAll(File("../${module.replace(':', '/')}/build.gradle.kts").readText())
                .map { it.groupValues[1] }
                .toSet()

        fun audiencesOf(module: String) = dependenciesOf(module).filter { it.startsWith(":audience:") }.toSet()

        "app builds every audience except operator" {
            audiencesOf("app") shouldBe
                setOf(":audience:login", ":audience:account", ":audience:admin", ":audience:product", ":audience:scim")
        }

        "ops builds only the operator audience" {
            audiencesOf("ops") shouldBe setOf(":audience:operator")
        }

        "worker and migrator build no audience" {
            audiencesOf("worker").shouldBeEmpty()
            audiencesOf("migrator").shouldBeEmpty()
        }

        "app, worker and ops build the audit context" {
            listOf("app", "worker", "ops").forEach { module ->
                dependenciesOf(module) shouldContain ":modules:audit"
            }
        }

        "app does not build the operators context, which only ops and worker use" {
            dependenciesOf("app") shouldNotContain ":modules:operators"
        }

        "contexts depend only along the graph" {
            ArchitectureRules.contextGraph.forEach { (context, allowed) ->
                val contexts = dependenciesOf("modules:$context").filter { it.startsWith(":modules:") }
                contexts.toSet() shouldBe allowed.map { ":modules:$it" }.toSet()
            }
        }
    })
