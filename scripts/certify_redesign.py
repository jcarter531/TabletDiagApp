#!/usr/bin/env python3
"""Build an evidence package for the redesign branch, never a production release approval."""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

BRANCH = "3.0-ui-redesign"
APK_NAME = "StudioBox-Android-3.0-Dev.apk"
SECURITY_PATHS = {
    f"app/src/main/java/com/tabletdiag/{name}.kt"
    for name in ("WriteGate", "Confirmation", "SecurityPolicy", "BluetoothAuthorization")
}
MIN_TESTS = 1412
MIN_OVERLAYS = 161
COUNTS = ("tests", "failures", "errors", "skipped")
SHA256 = re.compile(r"[0-9a-f]{64}")
SHA1 = re.compile(r"[0-9a-f]{40}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def contained_file(root, relative):
    path = Path(relative)
    require(not path.is_absolute() and bool(path.parts) and ".." not in path.parts,
            "Unsafe evidence path")
    candidate = root / path
    require(candidate.is_file() and not candidate.is_symlink(), "Missing evidence file: " + relative)
    require(candidate.resolve().is_relative_to(root.resolve()), "Evidence path escapes root")
    return candidate


def junit_counts(paths, expected):
    paths = sorted(paths)
    require(bool(paths), "Missing JUnit XML")
    counts = dict.fromkeys(COUNTS, 0)
    suites = set()
    for path in paths:
        root = ET.parse(path).getroot()
        require(root.tag == "testsuite", "Unexpected JUnit root")
        name = root.get("name")
        require(bool(name) and name not in suites, "Missing or duplicate JUnit suite")
        suites.add(name)
        for key in COUNTS:
            value = int(root.attrib[key])
            require(value >= 0, "Invalid JUnit count")
            counts[key] += value
    require(counts["tests"] == expected and all(counts[key] == 0 for key in COUNTS[1:]),
            f"Regression gate failed: {counts}")
    return counts


def verify_overlays(root, manifest, expected):
    require(isinstance(manifest, dict) and len(manifest) == expected, "Wrong protected overlay count")
    verified = {}
    for path, digest in sorted(manifest.items()):
        require(isinstance(digest, str) and SHA256.fullmatch(digest), "Invalid overlay hash")
        actual = sha256_file(contained_file(root, path))
        require(actual == digest, "Modified protected overlay: " + path)
        verified[path] = actual
    require(SECURITY_PATHS <= set(verified), "Protected security files missing from overlays")
    return verified


def verify_security(root, manifest):
    expected = {}
    for line in manifest.splitlines():
        match = re.fullmatch(r"([0-9a-f]{64}) [ *](.+)", line)
        require(match is not None, "Invalid locked security checksum record")
        digest, path = match.groups()
        require(path not in expected, "Duplicate locked security file")
        expected[path] = digest
    require(set(expected) == SECURITY_PATHS, "Locked security inventory must contain exactly four files")
    results = {}
    for path, digest in sorted(expected.items()):
        actual = sha256_file(contained_file(root, path))
        require(actual == digest, "Locked security checksum mismatch: " + path)
        results[path] = {"sha256": actual, "verified": True}
    return results


def parse_apk_signature(output):
    require(re.search(r"^Verified using v2 scheme \(APK Signature Scheme v2\): true\s*$",
                      output, re.MULTILINE), "APK v2 verification missing")
    cert = re.search(r"^Signer #1 certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$",
                     output, re.MULTILINE)
    require(cert is not None, "APK signer certificate digest missing")
    return {"v2_verified": True, "signer_certificate_sha256": cert.group(1).lower()}


def build_evidence(root, output, overlay_manifest, expected_tests, expected_overlays, apksigner):
    require(expected_tests >= MIN_TESTS and expected_overlays >= MIN_OVERLAYS,
            "Candidate regression floor cannot be reduced")
    branch = os.environ.get("GITHUB_REF_NAME", "")
    sha = os.environ.get("GITHUB_SHA", "")
    require(branch == BRANCH and SHA1.fullmatch(sha), "Wrong candidate branch or invalid commit")
    actual = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    require(actual == sha, "Checkout is not the requested GitHub commit")
    counts = junit_counts((root / "app/build/test-results/testDebugUnitTest").glob("TEST-*.xml"),
                          expected_tests)
    overlays = verify_overlays(root, json.loads(overlay_manifest.read_text()), expected_overlays)
    security = verify_security(root, (root / "ci/security_hashes.sha256").read_text())
    apk = contained_file(root, APK_NAME)
    signing = parse_apk_signature(subprocess.check_output(
        [str(apksigner), "verify", "--verbose", "--print-certs", str(apk)], cwd=root, text=True))
    signing["persistent_key_configured"] = bool(os.environ.get("STUDIOBOX_KEYSTORE"))
    output.mkdir(parents=True, exist_ok=False)
    apk_copy = output / APK_NAME
    shutil.copyfile(apk, apk_copy)
    require(sha256_file(apk_copy) == sha256_file(apk), "APK copy mismatch")
    source = output / "StudioBox-3.0-Source.tar.gz"
    subprocess.run(["git", "archive", "--format=tar.gz", "-o", str(source), sha],
                   cwd=root, check=True)
    dependencies = output / "debug-runtime-dependencies.txt"
    with dependencies.open("w", encoding="utf-8") as stream:
        subprocess.run(["./gradlew", ":app:dependencies", "--configuration", "debugRuntimeClasspath",
                        "--console=plain"], cwd=root, stdout=stream, check=True)
    require(dependencies.stat().st_size > 0, "Missing dependency inventory")
    checklist = output / "REDESIGN_ACCEPTANCE.md"
    shutil.copyfile(contained_file(root, "docs/REDESIGN_ACCEPTANCE.md"), checklist)
    files = {}
    for path in (apk_copy, source, dependencies, checklist):
        files[path.name] = {"sha256": sha256_file(path), "bytes": path.stat().st_size}
    evidence = {
        "schema": 1, "product": "StudioBox 3.0 Professional Engineering Edition",
        "branch": branch, "commit": sha,
        "generated_utc": datetime.now(timezone.utc).isoformat(),
        "junit": counts, "protected_overlay_count": len(overlays),
        "protected_overlays": overlays, "security_checksums": security,
        "lint": "lintDebug completed successfully before packaging",
        "apk_signature": signing, "files": files,
        "physical_tablet_verification": "PENDING",
        "visual_acceptance": "PENDING", "final_release_approved": False,
        "scope": "CI-verified redesign candidate; not a production release or physical hardware attestation",
    }
    manifest = output / "verification.json"
    manifest.write_text(json.dumps(evidence, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print(f"Candidate evidence recorded for {sha}: {counts['tests']} tests, {len(overlays)} overlays")
    print("Physical tablet and visual acceptance remain pending.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--overlays", type=Path, required=True)
    parser.add_argument("--expected-tests", type=int, required=True)
    parser.add_argument("--expected-overlays", type=int, required=True)
    parser.add_argument("--apksigner", type=Path, required=True)
    args = parser.parse_args()
    build_evidence(args.root.resolve(), args.output.resolve(), args.overlays.resolve(),
                   args.expected_tests, args.expected_overlays, args.apksigner.resolve())


if __name__ == "__main__":
    main()
