package idp.tenancy.domain

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FieldNamesTest :
    FunSpec({
        test("the name of every encrypted field stays as the stored ciphertext was sealed with") {
            listOf(
                REQUEST_CONTACT_FIELD to "tenant_requests.contact_ciphertext",
            ).forEach { (name, sealed) -> name shouldBe sealed }
        }
    })
