import importlib.util
import json
from pathlib import Path
import re
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('verify_release', Path(__file__).with_name('verify-release.py'))
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class ReleaseTest(unittest.TestCase):
    def test_release_identity(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'VERSION').write_text('0.1.0-alpha.1\n')
            (root / '.release-please-manifest.json').write_text('{".":"0.1.0-alpha.1"}')
            calls = []
            def git(*args):
                calls.append(args)
                return 'abc\n'
            release.verify(root, '0.1.0-alpha.1', git)
            self.assertEqual(calls[-1], ('merge-base', '--is-ancestor', 'abc', 'refs/remotes/origin/main'))
            for version in ('../evil', '0.1.0-SNAPSHOT', '0.2.0'):
                with self.assertRaises(ValueError):
                    release.verify(root, version, git)
            (root / '.release-please-manifest.json').write_text('{".":"0.2.0"}')
            with self.assertRaises(ValueError): release.verify(root, '0.1.0-alpha.1', git)
            (root / '.release-please-manifest.json').write_text('{".":"0.1.0-alpha.1"}')
            with self.assertRaises(ValueError):
                release.verify(root, '0.1.0-alpha.1', lambda *args: 'head' if args[-1] == 'HEAD' else 'other')
            def unrelated(*args):
                if args[0] == 'merge-base': raise RuntimeError('Not on main')
                return 'abc'
            with self.assertRaises(RuntimeError): release.verify(root, '0.1.0-alpha.1', unrelated)

    def test_release_manifest(self):
        self.assertEqual((ROOT / 'VERSION').read_text().strip(), json.loads((ROOT / '.release-please-manifest.json').read_text())['.'])
        config = json.loads((ROOT / 'release-please-config.json').read_text())['packages']['.']
        self.assertEqual(config['release-type'], 'simple')
        self.assertFalse(config['include-component-in-tag'])

    def test_ci_archives_every_published_module(self):
        spec = importlib.util.spec_from_file_location('maven_repo', ROOT / 'tools/release/maven_repo.py')
        publication = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(publication)
        workflow = (ROOT / '.github/workflows/check.bazel.yml').read_text()
        for module in publication.MODULES:
            self.assertIn(f'bazel-bin/tools/release/{module}/dev/elide/**', workflow)
        self.assertIn('bazel-bin/src/main/java/dev/trufflecel/processor/libprocessor.jar', workflow)

    def test_workflow_pins_and_credentials(self):
        for path in (ROOT / '.github/workflows').glob('*.yml'):
            text = path.read_text()
            self.assertNotIn('pull_request_target:', text)
            for action in re.findall(r'uses:\s*(\S+)', text):
                if action.startswith('./'): continue
                self.assertRegex(action, r'^[^@]+@[0-9a-f]{40}$', path.name)
            if 'runs-on:' in text:
                self.assertIn('step-security/harden-runner@', text)
            if 'actions/checkout@' in text:
                self.assertIn('persist-credentials: false', text)
        ci = (ROOT / '.github/workflows/ci.yml').read_text()
        self.assertIn('needs: [bazel, benchmarks]', ci)
        self.assertIn("needs.release.outputs.release_created == 'true'", ci)

    def test_api_reference_deploys_verified_release_with_isolated_pages_permissions(self):
        workflow = (ROOT / '.github/workflows/pages.yml').read_text()
        top = re.search(r'^permissions:\n(.*?)(?=^[^\s])', workflow, re.M | re.S).group(1)
        self.assertEqual(top.strip(), 'contents: read')
        build, deploy = workflow.split('\n  deploy:\n')
        self.assertIn("if: github.ref == 'refs/heads/main'", build)
        self.assertIn('ref: v${{ inputs.version }}', build)
        self.assertIn('run: python3 .github/scripts/verify-release.py', build)
        self.assertIn('bazel build //tools/docs:site "--//tools/release:version=$RELEASE_VERSION"', build)
        self.assertNotIn('pages: write', build)
        self.assertNotIn('id-token', build)
        self.assertIn('actions/upload-pages-artifact@', build)
        self.assertIn('    permissions:\n      pages: write\n      id-token: write\n    environment:\n      name: github-pages\n', deploy)
        self.assertNotIn('actions/checkout@', deploy)
        self.assertIn('actions/configure-pages@', deploy)
        self.assertIn('actions/deploy-pages@', deploy)
        theme = json.loads((ROOT / 'docs/doclet/theme.json').read_text())
        self.assertIn(theme['baseUrl'].rstrip('/'), deploy)
        ci = (ROOT / '.github/workflows/ci.yml').read_text()
        docs = ci.split('\n  docs:\n')[1]
        self.assertIn('needs: [release, publish]', docs)
        self.assertIn("if: needs.release.outputs.release_created == 'true'", docs)
        self.assertIn('uses: ./.github/workflows/pages.yml', docs)
        self.assertNotIn('secrets: inherit', docs)
        self.assertIn('//tools/docs:site', (ROOT / '.github/workflows/check.bazel.yml').read_text())

    def test_release_write_permissions_are_isolated(self):
        workflow = (ROOT / '.github/workflows/release-please.yml').read_text()
        top = re.search(r'^permissions:\n(.*?)(?=^[^\s])', workflow, re.M | re.S).group(1)
        self.assertEqual(top.strip(), 'contents: read')
        release, dispatch = workflow.split('  check-release-prs:\n')
        self.assertIn('      contents: write', release)
        self.assertNotIn('actions: write', release)
        self.assertIn('      actions: write', dispatch)
        self.assertNotIn('contents: write', dispatch)
        self.assertNotIn('actions/checkout@', dispatch)
        self.assertIn("needs.release.outputs.prs_created == 'true'", dispatch)
        self.assertIn("pr.baseBranchName !== 'main'", dispatch)
        self.assertIn("!pr.headBranchName.startsWith('release-please--')", dispatch)


if __name__ == '__main__':
    unittest.main()
