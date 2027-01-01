package idp.audience.scim.web

import idp.identity.application.DirectoryChange
import idp.identity.application.MemberEdit
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

private const val PATCH = "urn:ietf:params:scim:api:messages:2.0:PatchOp"
private val ADA = UUID.fromString("5d2c8a90-7b1e-4f43-9c55-0e6a3b1f2d47")
private val BOB = UUID.fromString("9a1e6c42-3f0b-4d8e-b7a5-1c2d3e4f5a60")

private fun json(text: String) = JsonMapper().readTree(text)

private fun patch(vararg operations: String) = json("""{"schemas":["$PATCH"],"Operations":[${operations.joinToString(",")}]}""")

private fun DirectoryChange.fields() = listOf(login, name, externalId, active)

private fun problem(block: () -> Unit) = shouldThrow<ScimProblem> { block() }.type

/** The bodies are those the documentation of Entra ID and Okta shows, with their quirks. */
class ScimInputTest :
    FunSpec({
        context("a whole user") {
            test("as Entra ID creates one, with nulls and a schema of its own spelling") {
                val body =
                    """
                    {"schemas":["urn:ietf:params:scim:schemas:core:2.0:User","urn:ietf:params:scim:schemas:extension:enterprise:2.0User"],
                     "externalId":"jyoung","userName":"jyoung@testuser.com","active":true,"addresses":null,"displayName":"Joy Young",
                     "emails":[{"type":"work","value":"jyoung@Contoso.com","primary":true}],"meta":{"resourceType":"User"},
                     "name":{"familyName":"Young","givenName":"Joy"},"phoneNumbers":null,"title":null,"manager":null}
                    """

                userOf(json(body)).fields() shouldBe listOf("jyoung@testuser.com", "Joy Young", "jyoung", true)
            }

            test("as Okta creates one, with a password that goes nowhere") {
                val body =
                    """
                    {"schemas":["urn:ietf:params:scim:schemas:core:2.0:User"],"userName":"test.user@okta.local",
                     "name":{"givenName":"Test","familyName":"User"},"emails":[{"primary":true,"value":"test.user@okta.local","type":"work"}],
                     "locale":"en-US","externalId":"00ujl29u0le5T6Aj10h7","groups":[],"password":"1mz050nq","active":true}
                    """

                userOf(json(body)).fields() shouldBe listOf("test.user@okta.local", "Test User", "00ujl29u0le5T6Aj10h7", true)
            }

            test("takes the display name, else the formatted one, else what there is of the two halves") {
                fun named(fields: String) = userOf(json("{$fields}")).name

                named(""""displayName":"A","name":{"formatted":"B","givenName":"C"}""") shouldBe "A"
                named(""""displayName":" ","name":{"formatted":"B","givenName":"C"}""") shouldBe "B"
                named(""""name":{"givenName":"C"}""") shouldBe "C"
                named(""""name":{"givenName":"","familyName":null}""") shouldBe null
                named(""""name":null""") shouldBe null
            }

            test("names its attributes in any case") {
                userOf(json("""{"USERNAME":"a@b.test","ACTIVE":false}""")).fields() shouldBe listOf("a@b.test", null, null, false)
            }

            test("of the wrong shape is refused") {
                problem { userOf(json("[]")) } shouldBe ScimProblem.Type.INVALID_SYNTAX
                problem { userOf(json("""{"userName":5}""")) } shouldBe ScimProblem.Type.INVALID_VALUE
                problem { userOf(json("""{"active":"maybe"}""")) } shouldBe ScimProblem.Type.INVALID_VALUE
                problem { userOf(json("""{"active":1}""")) } shouldBe ScimProblem.Type.INVALID_VALUE
            }
        }

        context("a patch of a user") {
            test("deactivates as each vendor writes it") {
                listOf(
                    """{"op":"Replace","path":"active","value":"False"}""",
                    """{"op":"replace","path":"active","value":false}""",
                    """{"op":"replace","value":{"active":false}}""",
                    """{"op":"Add","path":"urn:ietf:params:scim:schemas:core:2.0:User:active","value":"false"}""",
                ).forEach { userPatchOf(patch(it)).fields() shouldBe listOf(null, null, null, false) }
            }

            test("changes several attributes at once, with and without paths, and leaves the others aside") {
                val change =
                    userPatchOf(
                        patch(
                            """{"op":"replace","path":"emails[type eq \"work\"].value","value":"other@microsoft.com"}""",
                            """{"op":"Replace","path":"userName","value":"new@testuser.com"}""",
                            """{"op":"replace","value":{"displayName":"Bjfe","name.givenName":"Kkom","name.familyName":"Unua",
                                "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber":"Aklq"}}""",
                            """{"op":"Add","path":"manager","value":[{"value":"x"}]}""",
                        ),
                    )

                change.fields() shouldBe listOf("new@testuser.com", "Bjfe", null, null)
            }

            test("with one half of a name changes nothing, with both it does") {
                val family = """{"op":"Replace","path":"name.familyName","value":"Young"}"""
                val given = """{"op":"Replace","path":"name.givenName","value":"Joy"}"""

                userPatchOf(patch(family)).name shouldBe null
                userPatchOf(patch(family, given)).name shouldBe "Joy Young"
            }

            test("that removes something changes nothing") {
                userPatchOf(patch("""{"op":"remove","path":"displayName"}""", """{"op":"Remove","path":"externalId"}""")).fields() shouldBe
                    listOf(null, null, null, null)
            }

            test("of the wrong shape is refused") {
                listOf(
                    json("{}"),
                    json("""{"Operations":{}}"""),
                    json("""{"Operations":["x"]}"""),
                    patch("""{"op":"move","path":"active","value":true}"""),
                    patch("""{"path":"active","value":true}"""),
                    patch("""{"op":"remove"}"""),
                    patch("""{"op":"replace"}"""),
                    patch("""{"op":"replace","value":"x"}"""),
                ).forEach { problem { userPatchOf(it) } shouldBe ScimProblem.Type.INVALID_SYNTAX }
            }
        }

        context("a group") {
            test("comes whole, and an absent list of members is no empty one") {
                groupOf(json("""{"displayName":"Sales","externalId":"g","members":[{"value":"$ADA","display":"ada"}]}""")).run {
                    listOf(name, externalId, members) shouldBe listOf("Sales", "g", listOf(MemberEdit.Replace(setOf(ADA))))
                }
                groupOf(json("""{"displayName":"Sales","members":[]}""")).members shouldBe listOf(MemberEdit.Replace(emptySet()))
                groupOf(json("""{"displayName":"Sales"}""")).members.shouldBeEmpty()
            }

            test("gains and loses members as each vendor writes it, in the order given") {
                val edits =
                    groupPatchOf(
                        patch(
                            """{"op":"remove","path":"members[value eq \"$ADA\"]"}""",
                            """{"op":"Add","path":"members","value":[{"${'$'}ref":null,"value":"$BOB"}]}""",
                            """{"op":"Remove","path":"members","value":[{"value":"$BOB"}]}""",
                            """{"op":"replace","path":"members","value":[{"value":"$ADA"},{"value":"$BOB"}]}""",
                            """{"op":"remove","path":"members"}""",
                        ),
                    )

                edits.members shouldBe
                    listOf(
                        MemberEdit.Remove(setOf(ADA)),
                        MemberEdit.Add(setOf(BOB)),
                        MemberEdit.Remove(setOf(BOB)),
                        MemberEdit.Replace(setOf(ADA, BOB)),
                        MemberEdit.Replace(emptySet()),
                    )
            }

            test("is renamed with a path, and without one beside its ID, as Okta does") {
                groupPatchOf(patch("""{"op":"Replace","path":"displayName","value":"New"}""")).name shouldBe "New"
                groupPatchOf(patch("""{"op":"replace","value":{"id":"$ADA","displayName":"New"}}""")).run {
                    name shouldBe "New"
                    members.shouldBeEmpty()
                }
            }

            test("with a member that is no ID is refused") {
                listOf("""[{"value":"u1091"}]""", """[{}]""", """["$ADA"]""", """"$ADA"""").forEach {
                    problem { groupPatchOf(patch("""{"op":"add","path":"members","value":$it}""")) } shouldBe ScimProblem.Type.INVALID_VALUE
                }
            }
        }

        context("a filter") {
            test("compares one attribute, with the value in quotes or without") {
                listOf(
                    """userName eq "ada@acme.test"""" to ("username" to "ada@acme.test"),
                    "externalId eq jyoung" to ("externalid" to "jyoung"),
                    """emails[type eq "work"].value eq "ada@acme.test"""" to ("emails[type eq \"work\"].value" to "ada@acme.test"),
                    """displayName EQ "Sales \"EU\" \\ 1"""" to ("displayname" to """Sales "EU" \ 1"""),
                    """userName eq """"" to ("username" to ""),
                ).forEach { (text, wanted) -> ScimFilter.of(text).run { attribute to value } shouldBe wanted }
            }

            test("of any other form is refused") {
                listOf(
                    "",
                    "userName",
                    """userName ne "x"""",
                    """userName eq "x" and active eq true""",
                    """userName eq "x""",
                    "eq x",
                ).forEach {
                    problem { ScimFilter.of(it) } shouldBe ScimProblem.Type.INVALID_FILTER
                }
            }
        }
    })
