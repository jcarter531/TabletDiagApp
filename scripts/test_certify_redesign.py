import json
import tempfile
import unittest
from pathlib import Path

from certify_redesign import (
    SECURITY_PATHS, contained_file, junit_counts, parse_apk_signature,
    sha256_file, verify_overlays, verify_security,
)


class CandidateCertificationTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.hashes = {}
        for relative in sorted(SECURITY_PATHS):
            path = self.root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("fixture " + relative, encoding="utf-8")
            self.hashes[relative] = sha256_file(path)

    def junit(self, filename, name, tests=3, failures=0, errors=0, skipped=0):
        path = self.root / filename
        path.write_text(f'<testsuite name="{name}" tests="{tests}" failures="{failures}" '
                        f'errors="{errors}" skipped="{skipped}"/>', encoding="utf-8")
        return path

    def security_manifest(self):
        return "\n".join(f"{digest}  {path}" for path, digest in self.hashes.items()) + "\n"

    def test_junit_exact_total(self):
        a = self.junit("a.xml", "a")
        b = self.junit("b.xml", "b", tests=2)
        self.assertEqual(junit_counts([a, b], 5),
                         {"tests": 5, "failures": 0, "errors": 0, "skipped": 0})

    def test_absent_junit_rejected(self):
        with self.assertRaises(ValueError):
            junit_counts([], 0)

    def test_wrong_count_rejected(self):
        with self.assertRaises(ValueError):
            junit_counts([self.junit("x.xml", "x")], 4)

    def test_nonzero_junit_failure_error_skip_rejected(self):
        for key in ("failures", "errors", "skipped"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                junit_counts([self.junit("x.xml", "x", **{key: 1})], 3)

    def test_duplicate_suite_rejected(self):
        with self.assertRaises(ValueError):
            junit_counts([self.junit("a.xml", "same"), self.junit("b.xml", "same")], 6)

    def test_overlay_snapshot_verified(self):
        self.assertEqual(verify_overlays(self.root, self.hashes, 4), self.hashes)

    def test_wrong_overlay_count_rejected(self):
        with self.assertRaises(ValueError):
            verify_overlays(self.root, self.hashes, 5)

    def test_modified_overlay_rejected(self):
        (self.root / next(iter(self.hashes))).write_text("changed")
        with self.assertRaises(ValueError):
            verify_overlays(self.root, self.hashes, 4)

    def test_all_four_security_files_verified(self):
        result = verify_security(self.root, self.security_manifest())
        self.assertEqual(set(result), SECURITY_PATHS)
        self.assertTrue(all(value["verified"] for value in result.values()))

    def test_missing_or_duplicate_security_entry_rejected(self):
        lines = self.security_manifest().splitlines()
        for entries in (lines[:-1], lines + lines[:1]):
            with self.subTest(entries=entries), self.assertRaises(ValueError):
                verify_security(self.root, "\n".join(entries))

    def test_wrong_security_digest_rejected(self):
        (self.root / next(iter(self.hashes))).write_text("tampered")
        with self.assertRaises(ValueError):
            verify_security(self.root, self.security_manifest())

    def test_path_escape_rejected(self):
        with self.assertRaises(ValueError):
            contained_file(self.root, "../outside")

    def test_symlink_rejected(self):
        target = self.root / "target"
        target.write_text("fixture")
        (self.root / "link").symlink_to(target)
        with self.assertRaises(ValueError):
            contained_file(self.root, "link")

    def test_signature_requires_v2_and_signer_digest(self):
        output = "Verified using v2 scheme (APK Signature Scheme v2): true\n"
        output += "Signer #1 certificate SHA-256 digest: " + "a" * 64 + "\n"
        self.assertEqual(parse_apk_signature(output), {
            "v2_verified": True, "signer_certificate_sha256": "a" * 64,
        })

    def test_signature_missing_v2_or_certificate_rejected(self):
        for output in (
            "Verified using v2 scheme (APK Signature Scheme v2): false\n"
            + "Signer #1 certificate SHA-256 digest: " + "a" * 64,
            "Verified using v2 scheme (APK Signature Scheme v2): true",
        ):
            with self.subTest(output=output), self.assertRaises(ValueError):
                parse_apk_signature(output)


if __name__ == "__main__":
    unittest.main()
