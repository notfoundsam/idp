import contextlib
import io
import tempfile
import unittest
from pathlib import Path

import edit


def block(path, old, new, mark=""):
    return "\n".join([f"@@ {path}", f"<<<<<<<{mark}", *old, "=======", *new, ">>>>>>>"])


class EditTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        (self.root / "a.kt").write_text("one\ntwo\nthree\ntwo\n")
        (self.root / "b.md").write_text("имя\n")

    def edit(self, *blocks):
        with contextlib.redirect_stdout(io.StringIO()) as said:
            edit.main("\n\n".join(blocks), self.root)
        return said.getvalue().strip()

    def refused(self, *blocks):
        before = {path: path.read_bytes() for path in self.root.rglob("*") if path.is_file()}
        with self.assertRaises(SystemExit) as refusal:
            self.edit(*blocks)
        self.assertEqual({path: path.read_bytes() for path in self.root.rglob("*") if path.is_file()}, before)
        return str(refusal.exception)

    def text(self, name="a.kt"):
        return (self.root / name).read_text()

    def test_edits_of_several_files_apply_together(self):
        said = self.edit(block("a.kt", ["one", "two"], ["1", "2"]), block("a.kt", ["2"], ["zwei"]), block("b.md", ["имя"], ["name"]))
        self.assertEqual((self.text(), self.text("b.md")), ("1\nzwei\nthree\ntwo\n", "name\n"))
        self.assertEqual(said, "3 edits in 2 files: a.kt, b.md")

    def test_one_edit_that_does_not_apply_stops_all_and_each_is_named(self):
        said = self.refused(block("a.kt", ["one"], ["1"]), block("a.kt", ["thre e"], ["3"]), block("c.kt", ["x"], ["y"]), block("a.kt", ["two"], ["2"]))
        self.assertIn("edit 2, a.kt: not found, the nearest to its first line is line 3: three", said)
        self.assertIn("edit 3, c.kt: no such file", said)
        self.assertIn("edit 4, a.kt: found 2 times", said)

    def test_all_replaces_every_occurrence(self):
        self.edit(block("a.kt", ["two"], ["2"], " all"))
        self.assertEqual(self.text(), "one\n2\nthree\n2\n")

    def test_a_removed_line_leaves_no_empty_one(self):
        self.edit(block("a.kt", ["one"], []), block("a.kt", ["three"], []))
        self.assertEqual(self.text(), "two\ntwo\n")

    def test_a_part_of_a_line_is_replaced_within_it(self):
        self.edit(block("a.kt", ["hre"], []))
        self.assertEqual(self.text(), "one\ntwo\nte\ntwo\n")

    def test_an_edit_without_an_old_text_creates_a_file_but_overwrites_none(self):
        self.edit(block("new/c.kt", [], ["first", "second"]))
        self.assertEqual(self.text("new/c.kt"), "first\nsecond\n")
        self.assertIn("the file exists", self.refused(block("a.kt", [], ["x"])))

    def test_a_file_keeps_its_mode_and_no_temporary_one_stays(self):
        (self.root / "a.kt").chmod(0o755)
        self.edit(block("a.kt", ["one"], ["1"]))
        self.assertEqual((self.root / "a.kt").stat().st_mode & 0o777, 0o755)
        self.assertEqual(sorted(path.name for path in self.root.iterdir()), ["a.kt", "b.md"])

    def test_malformed_input_changes_nothing(self):
        self.assertIn("no edit", self.refused(""))
        self.assertIn("before the first @@", self.refused("<<<<<<<\none\n=======\n1\n>>>>>>>"))
        self.assertIn("no >>>>>>>", self.refused("@@ a.kt\n<<<<<<<\none\n=======\n1"))
        self.assertIn("expected @@ path", self.refused("@@ a.kt\none"))


if __name__ == "__main__":
    unittest.main()
