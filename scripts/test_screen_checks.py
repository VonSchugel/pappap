import base64
import io
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

from PIL import Image

import screen_checks


class ScreenChecks(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        screen = Image.new("RGB", (16, 32), "white")
        screen.putpixel((4, 4), (0, 0, 0))
        buffer = io.BytesIO()
        screen.save(buffer, "PNG")
        self.data = buffer.getvalue()

    def check(self, command, expected, path=None):
        output, errors = io.StringIO(), io.StringIO()
        with redirect_stdout(output), redirect_stderr(errors):
            code = screen_checks.main([command, str(path or self.root)])
        self.assertEqual(code, expected, errors.getvalue())
        return output.getvalue(), errors.getvalue()

    def test_validate_partial_name_without_modification(self):
        path = self.root / "today.png.part"
        path.write_bytes(self.data)
        self.check("validate", 0, path)
        self.assertEqual(list(self.root.iterdir()), [path])
        self.assertEqual(path.read_bytes(), self.data)

    def test_reject_failed_transfers_and_corruption(self):
        path = self.root / "today.png.part"
        damaged = bytearray(self.data)
        damaged[damaged.index(b"IDAT") + 4] ^= 1
        for data in (b"", b"run-as: unknown package", self.data[:8],
                     self.data[:-1], damaged, self.data + b"adb: error"):
            with self.subTest(length=len(data)):
                path.write_bytes(data)
                self.check("validate", 1, path)

    def test_reject_blank_and_invisible_screens(self):
        path = self.root / "today.png"
        Image.new("RGB", (16, 32), "white").save(path)
        self.check("validate", 1, path)
        transparent = Image.new("RGBA", (16, 32))
        transparent.putpixel((0, 0), (255, 0, 0, 0))
        transparent.save(path)
        self.check("validate", 1, path)

    def test_complete_requires_all_thirteen_and_no_leftovers(self):
        self.assertEqual(len(screen_checks.EXPECTED), 13)
        for name in screen_checks.EXPECTED:
            (self.root / f"{name}.png").write_bytes(self.data)
        self.check("complete", 0)
        (self.root / "stale.png").write_bytes(self.data)
        (self.root / "story-reader.png").rename(self.root / "story-reader.png.part")
        _, errors = self.check("complete", 1)
        self.assertIn("story-reader.png:", errors)
        self.assertIn("story-reader.png.part:", errors)
        self.assertIn("stale.png:", errors)

    def test_review_reports_errors_and_only_emits_intact_groups(self):
        for name in screen_checks.EXPECTED - {"today"}:
            (self.root / f"{name}.png").write_bytes(self.data)
        (self.root / "lookup.png").write_bytes(self.data[:-5])
        output, errors = self.check("review", 1)
        self.assertIn("today.png:", errors)
        self.assertIn("lookup.png:", errors)
        proofs = {}
        for line in output.splitlines():
            label, payload = line.split()
            proofs[label] = proofs.get(label, "") + payload
        self.assertEqual(set(proofs), {"UI_PROOF_writing", "UI_PROOF_weather"})
        for proof in proofs.values():
            with Image.open(io.BytesIO(base64.b64decode(proof, validate=True))) as image:
                image.load()
                self.assertEqual(image.format, "JPEG")
                self.assertEqual(image.size, (32, 32))
