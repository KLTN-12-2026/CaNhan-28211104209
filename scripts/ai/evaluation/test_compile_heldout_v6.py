"""Tests for the chat-v6 heldout compiler (V6). Synthetic input only; no heldout is ever read here."""
import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import chat_scoring as cs
import compile_heldout_v5 as v5
import compile_heldout_v6 as v6
import test_compile_heldout_v5 as t5  # the synthetic rows only; its tests are not collected here

KB = cs.load_knowledge()


class CompileHeldoutV6Tests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.src, self.out = self.dir / 'heldout-input.csv', self.dir / 'heldout.json'

    def tearDown(self):
        self.tmp.cleanup()

    def test_a_full_outside_input_compiles_into_a_loadable_chat_v6_split(self):
        self.src.write_bytes(t5.to_csv(t5.full_rows()))
        report = v6.compile_heldout(self.src, self.out, 'Người ngoài', '2026-12-02', 'outside', KB)
        self.assertEqual((30, 8, 'OUTSIDE_WRITTEN'), (report['cases'], report['conversations'], report['status']))
        doc = cs.load_split(self.out, KB)
        self.assertEqual(('chat-v6', 'heldout', 'OUTSIDE_WRITTEN'), (doc['version'], doc['split'], doc['status']))
        self.assertIn('a person outside the project', doc['source'])
        self.assertIn('compile_heldout_v6.py', doc['note'])
        self.assertNotIn('compile_heldout_v5.py', doc['note'])
        self.assertNotIn(t5.SECRET, json.dumps(report), 'the report holds counts and hashes only')
        self.assertIn('chat-v6', cs.VERSIONS)

    def test_a_frozen_heldout_is_never_overwritten(self):
        self.src.write_bytes(t5.to_csv(t5.full_rows()))
        self.out.write_bytes(b'{"frozen": true}\n')
        with self.assertRaisesRegex(v5.HeldoutError, 'never overwritten'):
            v6.compile_heldout(self.src, self.out, 'Người ngoài', '2026-12-02', 'outside', KB)
        self.assertEqual(b'{"frozen": true}\n', self.out.read_bytes())

    def test_the_v6_template_is_refused_until_its_examples_are_replaced(self):
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v6.main(['check', '--input', str(v6.V6 / 'heldout-input.template.csv'), '--author', 'x',
                            '--written-on', '2026-12-02', '--writer', 'outside'])
        self.assertEqual(1, code)
        self.assertIn('template example left in', report.getvalue())

    def test_too_few_cases_are_refused_without_showing_a_message(self):
        self.src.write_bytes(t5.to_csv(t5.full_rows()[3:]))
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v6.main(['compile', '--input', str(self.src), '--out', str(self.out), '--author', 'x',
                            '--written-on', '2026-12-02', '--writer', 'outside'])
        self.assertEqual(1, code)
        self.assertIn('not enough: cases 29/30, conversations 7/8', report.getvalue())
        self.assertNotIn(t5.SECRET, report.getvalue())
        self.assertFalse(self.out.exists())

    def test_the_defaults_point_at_chat_v6(self):
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            v6.main(['check', '--author', 'x', '--written-on', '2026-12-02'])  # --writer is required
        self.assertEqual('chat-v6', v6.V6.name)
        # Since 04/12/2026 the pack carries the frozen set; test_chat_scoring.py pins both files by hash.
        self.assertTrue((v6.V6 / 'heldout.json').is_file(), 'the frozen heldout sits where the defaults point')
        self.assertTrue((v6.V6 / 'heldout-input.csv').is_file(), 'the frozen written input sits where the defaults point')

    def test_the_code_table_prints_every_answer_whole(self):
        text = v6.index_markdown(KB)
        answers = {k: e for k, e in KB['entries'].items() if e['kind'] == 'ANSWER'}
        self.assertEqual(len(answers), text.count('\n| K-'))
        self.assertNotIn(' …', text, 'F5: no answer is cut')
        self.assertIn('| Mã | Nhóm | Chủ đề | Câu trả lời |', text)
        self.assertIn('compile_heldout_v6.py index', text)
        for kid, e in answers.items():
            whole = ' '.join(e['answer'].split()).replace('|', '/')
            self.assertIn(f'| {whole} |', text, kid)
        self.assertEqual(text, (v6.V6 / 'KNOWLEDGE-INDEX.md').read_text(encoding='utf-8'), 'the committed index is current')

    def test_chat_v5_output_is_unchanged(self):
        text = v5.index_markdown(KB)
        self.assertIn('| Mã | Nhóm | Chủ đề | Phần đầu câu trả lời |', text)
        self.assertIn('compile_heldout_v5.py index', text)
        self.assertEqual(text, (v5.V5 / 'KNOWLEDGE-INDEX.md').read_text(encoding='utf-8'))


if __name__ == '__main__':
    unittest.main()
