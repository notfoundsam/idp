package idp.sharedkernel.testing

import idp.sharedkernel.persistence.DatabaseTokens

/**
 * Tokens for a program that a test starts under `prod` or `staging`, which log in without a password. IAM is out of reach of a test,
 * so the token is the password of the role in [TestDatabase], which is its name.
 */
class TestDatabaseTokens : DatabaseTokens {
    override fun token(
        host: String,
        port: Int,
        user: String,
    ): String = user
}

/** The settings of the database under a deployed profile, over those of a local one. [TestDatabaseTokens] goes beside the program. */
fun TestDatabase.deployed(): Array<String> =
    arrayOf("--spring.datasource.url=$verifiedUrl", "--spring.datasource.password=", "--DB_IAM_REGION=eu-central-1")
