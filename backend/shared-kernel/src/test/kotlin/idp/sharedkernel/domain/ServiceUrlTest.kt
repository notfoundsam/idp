package idp.sharedkernel.domain

import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class ServiceUrlTest :
    FunSpec({
        context("taken") {
            withData(
                "https://api.example.com/scim/v2" to "https://api.example.com/scim/v2",
                " https://api.example.com/scim/v2/ " to "https://api.example.com/scim/v2",
                "https://api.example.com" to "https://api.example.com",
                "https://api.example.com:443/scim" to "https://api.example.com:443/scim",
                "https://xn--e1afmkfd.xn--p1ai/scim" to "https://xn--e1afmkfd.xn--p1ai/scim",
            ) { (raw, value) -> ServiceUrl.parse(raw)?.value shouldBe value }
        }

        context("refused") {
            withData(
                nameFn = { "'${it.take(60)}'" },
                "http://api.example.com/scim",
                "https://api.example.com:8443/scim",
                "https://user:secret@api.example.com/scim",
                "https://api.example.com/scim?tenant=1",
                "https://api.example.com/scim#part",
                "https://api.example.com/a/../b",
                "https://localhost/scim",
                "https://127.0.0.1/scim",
                "https://127.1/scim",
                "https://2130706433/scim",
                "https://0x7f.1/scim",
                "https://10.0.0.0x1/scim",
                "https://[::1]/scim",
                "https:///scim",
                "https://api.example.com:0x1bb/scim",
                "ftp://api.example.com/scim",
                "api.example.com/scim",
                "not a url",
                "",
                "https://api.example.com/" + "a".repeat(2048),
            ) { ServiceUrl.parse(it).shouldBeNull() }
        }

        test("a local environment takes plain HTTP to a name without a domain, and still no user info") {
            ServiceUrl.parse("http://scim:8080/v2", local = true)?.value shouldBe "http://scim:8080/v2"
            ServiceUrl.parse("http://me@scim:8080/v2", local = true).shouldBeNull()
            ServiceUrl.parse("ftp://scim/v2", local = true).shouldBeNull()
        }
    })
