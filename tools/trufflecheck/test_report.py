# Copyright (c) 2026 Elide Technologies, Inc. and TruffleCEL contributors
# SPDX-License-Identifier: Apache-2.0 OR MIT
import importlib.util
import json
import pathlib
import re
import unittest

HERE = pathlib.Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("report", HERE / "report.py")
report = importlib.util.module_from_spec(spec)
spec.loader.exec_module(report)

LOG = """\
INFO: From Building src/main/java/dev/trufflecel/libtrufflecel.jar (63 source files):
src/main/java/dev/trufflecel/ExprNode.java:41: warning: [TruffleMissingBoundary] 'Map.get' must not be inlined into compiled code. Call it from a @TruffleBoundary method.
      return cache.get(key);
                      ^
    (see https://github.com/elide-dev/trufflecheck#trufflemissingboundary)
src/main/java/dev/trufflecel/ExprNode.java:41: warning: [TruffleMissingBoundary] 'Map.get' must not be inlined into compiled code. Call it from a @TruffleBoundary method.
      return cache.get(key);
                      ^
src/test/java/dev/trufflecel/ParserTest.java:9: warning: [MissingOverride] run implements method in Runnable; expected @Override
  public void run() {}
              ^
bazel-out/cfg/bin/third_party/Gen.java:3: warning: [deprecation] old() in Gen has been deprecated
src/main/java/dev/trufflecel/CelLanguage.java:216: warning: [deprecation] asHostObject(Object) in Env has been deprecated
src/main/java/dev/trufflecel/Values.java:7: warning: [TruffleStackfulException] Filling in a stack trace walks the stack.
    if (a) throw new IllegalStateException(); else throw new IllegalStateException();
                 ^
src/main/java/dev/trufflecel/Values.java:7: warning: [TruffleStackfulException] Filling in a stack trace walks the stack.
    if (a) throw new IllegalStateException(); else throw new IllegalStateException();
                                                         ^
"""
SEVERITY = {"TruffleMissingBoundary": "ERROR", "MissingOverride": "WARN"}
META = {"errorprone": "2.50.0", "trufflecheck": "0.1.1", "nullaway": "0.14.3"}


class ParseTest(unittest.TestCase):
    def setUp(self):
        self.parsed = report.parse(LOG)
        self.findings = {(f["path"], f["line"], f["check"]): f for f in self.parsed}

    def test_deduplicates_and_skips_generated_sources(self):
        self.assertEqual(len(self.parsed), 5)
        self.assertFalse(any(path.startswith("bazel-out/") for path, _, _ in self.findings))

    def test_compiler_profile_excludes_processor_output_but_checks_source_jars(self):
        config = (HERE / "errorprone.bazelrc").read_text(encoding="utf-8")
        pattern = re.findall(r"^build:trufflecheck --javacopt=-XepExcludedPaths:(.*)$", config, re.M)[-1]
        for tmp in ("/tmp", "/private/var/folders/worker/T"):
            self.assertRegex(f"{tmp}/elide-javabuilder-gensrc123/dev/trufflecel/CelLanguageOptionDescriptors.java", pattern)
            self.assertNotRegex(f"{tmp}/elide-javabuilder-srcjars123/0/dev/trufflecel/Checker.java", pattern)
        self.assertNotRegex("src/main/java/dev/trufflecel/Checker.java", pattern)
        self.assertNotRegex("src/elide-javabuilder-gensrcExtra/Checker.java", pattern)

    def test_elide_generated_sources_are_counted_separately(self):
        paths = [
            "/tmp/elide-javabuilder-gensrc123/dev/trufflecel/InstrumentProvider.java",
            "/tmp/elide-javabuilder-srcjars42/0/dev/cel/expr/conformance/proto2/TestAllTypes.java",
            "/tmp/elide-javabuilder-srcjars42/0/dev/trufflecel/Checker.java",
            "src/main/java/dev/trufflecel/Checker.java",
        ]
        source, counts = report.split_generated({"path": path, "check": "NullAway"} for path in paths)
        self.assertEqual([item["path"] for item in source], paths[2:])
        self.assertEqual(counts, {"NullAway": 2})

    def test_reads_column_from_caret(self):
        finding = self.findings[("src/main/java/dev/trufflecel/ExprNode.java", 41, "TruffleMissingBoundary")]
        self.assertEqual(finding["column"], 23)
        self.assertEqual(finding["snippet"], "return cache.get(key);")
        javac = self.findings[("src/main/java/dev/trufflecel/CelLanguage.java", 216, "deprecation")]
        self.assertIsNone(javac["column"])

    def test_keeps_distinct_columns_on_one_line(self):
        columns = sorted(f["column"] for f in self.parsed if f["path"].endswith("Values.java"))
        self.assertEqual(columns, [18, 58])

    def test_severity_and_priority(self):
        self.assertEqual(report.effective("deprecation", SEVERITY), "WARN")
        self.assertEqual(report.effective("DeadException", SEVERITY), "ERROR")
        boundary = self.findings[("src/main/java/dev/trufflecel/ExprNode.java", 41, "TruffleMissingBoundary")]
        override = self.findings[("src/test/java/dev/trufflecel/ParserTest.java", 9, "MissingOverride")]
        self.assertEqual(report.priority(boundary, "ERROR"), 1)
        self.assertEqual(report.priority(override, "WARN"), 4)


class MarkdownTest(unittest.TestCase):
    def test_probe_distinguishes_skipped_and_clean(self):
        meta = dict(META, date="2026-12-18", commit="abc", targets=1, failures="")
        skipped = report.render([], [], SEVERITY, dict(meta, probe=False))
        self.assertIn("Probe not run.", skipped)
        self.assertNotIn("No findings.", skipped)
        clean = report.render([], [], SEVERITY, dict(meta, probe=True))
        self.assertIn("No findings.", clean)
        self.assertIn("NullAway in profile | **0**", clean)

    def test_probe_does_not_inflate_profile_count(self):
        findings = report.parse(LOG.replace("MissingOverride", "NullAway"))
        probe = [item for item in findings if item["check"] == "NullAway"]
        meta = dict(META, date="2026-12-18", commit="abc", targets=1, failures="", probe=True)
        text = report.render(findings, probe, SEVERITY, meta)
        self.assertIn("Findings | **5**", text)
        self.assertIn("NullAway in profile | **1**", text)
        self.assertIn("NullAway probe | **1**", text)


class SarifTest(unittest.TestCase):
    def test_document(self):
        findings = [f for f in report.parse(LOG) if not f["path"].endswith("Values.java")]
        document = json.loads(json.dumps(report.sarif(findings, SEVERITY, META)))
        self.assertEqual(document["version"], "2.1.0")
        run = document["runs"][0]
        rules = run["tool"]["driver"]["rules"]
        self.assertEqual([rule["id"] for rule in rules], ["MissingOverride", "TruffleMissingBoundary", "deprecation"])
        self.assertEqual(rules[1]["helpUri"], "https://github.com/elide-dev/trufflecheck#trufflemissingboundary")
        self.assertNotIn("helpUri", rules[2])
        self.assertEqual(len(run["results"]), 3)
        for result in run["results"]:
            self.assertEqual(rules[result["ruleIndex"]]["id"], result["ruleId"])
            location = result["locations"][0]["physicalLocation"]
            self.assertEqual(location["artifactLocation"]["uriBaseId"], "%SRCROOT%")
            self.assertFalse(location["artifactLocation"]["uri"].startswith("/"))
        boundary = next(r for r in run["results"] if r["ruleId"] == "TruffleMissingBoundary")
        self.assertEqual(boundary["level"], "error")
        self.assertEqual(boundary["locations"][0]["physicalLocation"]["region"], {"startLine": 41, "startColumn": 23})
        self.assertEqual(boundary["properties"], {"priority": "P1", "area": "main"})


class WriteTest(unittest.TestCase):
    def test_creates_missing_directories(self):
        import tempfile
        with tempfile.TemporaryDirectory() as folder:
            target = pathlib.Path(folder) / "build" / "reports" / "trufflecheck.profile.log"
            report.write(target, "log")
            self.assertEqual(target.read_text(encoding="utf-8"), "log")


class ProfileTest(unittest.TestCase):
    def test_reads_enforced_severities(self):
        severity = report.severities(HERE.parents[1])
        self.assertEqual(severity["TruffleMissingBoundary"], "ERROR")
        self.assertEqual(severity["FieldCanBeFinal"], "OFF")
        self.assertEqual(severity["NullAway"], "ERROR")


if __name__ == "__main__":
    unittest.main()
