import unittest
from types import SimpleNamespace

import sql


class SqlTest(unittest.TestCase):
    def setUp(self):
        self.commands = []

    def answering(self, *outputs, returncode=0):
        answers = iter(outputs)

        def run(command, **_):
            self.commands.append(command)
            return SimpleNamespace(returncode=returncode, stdout=next(answers, ""), stderr="connection refused")

        return run

    def settings(self):
        return next(part for part in self.commands[-1] if part.startswith("PGOPTIONS="))

    def test_it_reads_platform_and_changes_nothing_by_default(self):
        self.assertEqual(sql.main(["select 1", "\\dt"], self.answering()), 0)
        self.assertEqual(self.commands[-1][-4:], ["-c", "select 1", "-c", "\\dt"])
        self.assertIn("search_path=platform,platform", self.settings())
        self.assertIn("default_transaction_read_only=on", self.settings())

    def test_a_tenant_is_found_by_its_subdomain(self):
        sql.main(["--tenant", "acme", "--write", "select 1"], self.answering("16034baa-209a-4659-9b99-ba174c0ea597\n"))
        self.assertIn("search_path=tenant_16034baa209a46599b99ba174c0ea597,platform", self.settings())
        self.assertIn("default_transaction_read_only=off", self.settings())

    def test_an_unknown_or_malformed_tenant_runs_nothing(self):
        with self.assertRaises(SystemExit):
            sql.main(["--tenant", "nope", "select 1"], self.answering(""))
        self.assertEqual(len(self.commands), 1)
        with self.assertRaises(SystemExit):
            sql.main(["--tenant", "a' or true --", "select 1"], self.answering())
        self.assertEqual(len(self.commands), 1)

    def test_a_database_that_is_down_says_so(self):
        with self.assertRaisesRegex(SystemExit, "connection refused"):
            sql.main(["--tenant", "acme", "select 1"], self.answering("", returncode=1))

    def test_the_exit_code_is_the_one_of_psql(self):
        self.assertEqual(sql.main(["select nope"], self.answering(returncode=1)), 1)


if __name__ == "__main__":
    unittest.main()
