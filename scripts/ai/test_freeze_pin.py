"""Tests for the P3-M3.1 freeze pin. A throwaway git repository and a fake Ollama model folder; no model is called."""
import argparse
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import freeze_pin as fp

GROUPS = {'prompts': ['src/Prompt.java'], 'dataset': ['data'], 'thresholds': ['data/latency.json']}


def git(root, *args):
    subprocess.run(['git', '-C', str(root), *args], check=True, capture_output=True)


class FreezePinTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        base = Path(self.tmp.name)
        self.root, self.models = base / 'repo', base / 'models'
        (self.root / 'src').mkdir(parents=True)
        (self.root / 'data' / '__pycache__').mkdir(parents=True)
        (self.root / 'src' / 'Prompt.java').write_text('class Prompt { String text = "Bạn là trợ lý"; }', encoding='utf-8')
        (self.root / 'data' / 'dev.json').write_text('[1]', encoding='utf-8')
        (self.root / 'data' / 'latency.json').write_text('{"p50Ms": 12000}', encoding='utf-8')
        (self.root / 'data' / '__pycache__' / 'x.pyc').write_bytes(b'cache')
        (self.root / 'README.md').write_text('outside every group', encoding='utf-8')
        git(self.root, 'init', '-q')
        git(self.root, '-c', 'user.name=t', '-c', 'user.email=t@example.test', 'add', '-A')
        git(self.root, '-c', 'user.name=t', '-c', 'user.email=t@example.test', 'commit', '-qm', 'base')
        manifest = self.models / 'manifests' / 'registry.ollama.ai' / 'library' / 'qwen3'
        manifest.mkdir(parents=True)
        self.manifest = manifest / '8b'
        self.write_manifest('sha256:' + 'a' * 64)
        self.pin = self.root.parent / 'out' / 'PIN.json'

    def tearDown(self):
        self.tmp.cleanup()

    def write_manifest(self, weights):
        self.manifest.write_text(json.dumps({'layers': [
            {'mediaType': 'application/vnd.ollama.image.model', 'digest': weights, 'size': 5},
            {'mediaType': 'application/vnd.ollama.image.template', 'digest': 'sha256:' + 'b' * 64, 'size': 1}]}), encoding='utf-8')

    def create(self, out=None):
        return fp.create(argparse.Namespace(out=str(out or self.pin), model='qwen3:8b', ollama_models=str(self.models),
                                            graph_manifest=None), root=self.root, groups=GROUPS)

    def check(self):
        return fp.check(argparse.Namespace(pin=str(self.pin)), root=self.root)

    def commit(self, message):
        git(self.root, '-c', 'user.name=t', '-c', 'user.email=t@example.test', 'commit', '-qam', message)

    def test_a_fresh_pin_records_every_group_and_checks_frozen(self):
        pin = self.create()
        self.assertEqual(fp.SCHEMA, pin['schemaVersion'])
        self.assertEqual({'prompts': 1, 'dataset': 2, 'thresholds': 1}, {k: g['fileCount'] for k, g in pin['groups'].items()})
        self.assertNotIn('data/__pycache__/x.pyc', pin['groups']['dataset']['files'], 'caches are not inputs')
        self.assertEqual('sha256:' + 'a' * 64, pin['model']['layers']['model']['digest'])
        self.assertEqual(40, len(pin['head']))
        self.assertEqual(0, self.check())

    def test_a_changed_prompt_is_drift_and_named(self):
        self.create()
        (self.root / 'src' / 'Prompt.java').write_text('class Prompt { String text = "khác"; }', encoding='utf-8')
        self.commit('prompt edit')
        found = fp.drift(json.loads(self.pin.read_text(encoding='utf-8')),
                         fp.build(self.root, GROUPS, self.models, 'qwen3:8b', None))
        self.assertEqual(['prompts: changed src/Prompt.java'], found)
        self.assertEqual(1, self.check())

    def test_added_or_removed_dataset_files_and_a_new_model_are_drift(self):
        self.create()
        (self.root / 'data' / 'heldout.json').write_text('[]', encoding='utf-8')
        (self.root / 'data' / 'dev.json').unlink()
        self.write_manifest('sha256:' + 'c' * 64)
        found = fp.drift(json.loads(self.pin.read_text(encoding='utf-8')),
                         fp.build(self.root, GROUPS, self.models, 'qwen3:8b', None))
        self.assertIn('dataset: added data/heldout.json', found)
        self.assertIn('dataset: removed data/dev.json', found)
        self.assertIn('model: manifest or layers changed for qwen3:8b', found)

    def test_a_commit_outside_the_groups_stays_frozen(self):
        self.create()
        (self.root / 'README.md').write_text('report written after the run', encoding='utf-8')
        self.commit('report')
        self.assertEqual(0, self.check())

    def test_create_refuses_modified_pinned_files_an_existing_pin_and_a_missing_model(self):
        (self.root / 'data' / 'latency.json').write_text('{"p50Ms": 99999}', encoding='utf-8')
        with self.assertRaisesRegex(SystemExit, 'commit first: data/latency.json'):
            self.create()
        self.assertFalse(self.pin.exists(), 'nothing written for a dirty tree')
        git(self.root, 'checkout', '--', 'data/latency.json')
        self.create()
        with self.assertRaisesRegex(SystemExit, 'pin exists'):
            self.create()
        self.manifest.unlink()
        with self.assertRaisesRegex(SystemExit, 'model manifest missing'):
            self.create(self.root.parent / 'out' / 'OTHER.json')

    def test_the_real_groups_name_the_files_the_freeze_is_about(self):
        prompts = fp.GROUPS['prompts']
        for name in ('ChatPromptBuilder.java', 'QwenChatModel.java', 'QwenCriteriaParser.java', 'CriteriaExtractionContract.java'):
            self.assertTrue(any(p.endswith(name) for p in prompts), name)
            self.assertTrue(any((fp.REPO / p).is_file() for p in prompts if p.endswith(name)), name + ' exists')
        self.assertFalse(any(p.endswith('QwenItinerarySequencePlanner.java') for p in prompts), 'G3: planner removed')
        self.assertEqual(['scripts/ai/evaluation/latency-thresholds.json'], fp.GROUPS['thresholds'])
        self.assertIn('backend/src/main/resources/ai/kdrive-knowledge.json', fp.GROUPS['catalog'])


if __name__ == '__main__':
    unittest.main()
