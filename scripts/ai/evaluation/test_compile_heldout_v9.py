"""Tests for the chat-v9 heldout compiler. Synthetic input only; no heldout is ever read here."""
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
import compile_heldout_v9 as v9
import test_compile_heldout_v5 as t5  # the synthetic rows only; its tests are not collected here
from test_compile_heldout_v8 import rows_in_2027

KB = cs.load_knowledge()


class CompileHeldoutV9Tests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.src, self.out = self.dir / 'heldout-input.csv', self.dir / 'heldout.json'

    def tearDown(self):
        self.tmp.cleanup()

    def check(self, rows):
        self.src.write_bytes(t5.to_csv(rows))
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v9.main(['check', '--input', str(self.src), '--author', 'x', '--written-on', '2026-12-08',
                            '--writer', 'ai-agent'])
        self.assertNotIn(t5.SECRET, report.getvalue(), 'output never shows a message')
        return code, report.getvalue()

    def test_a_full_input_compiles_into_a_loadable_chat_v9_split(self):
        self.src.write_bytes(t5.to_csv(rows_in_2027()))
        report = v9.compile_heldout(self.src, self.out, 'x', '2026-12-08', 'ai-agent', KB)
        self.assertEqual((30, 8, 'AI_AGENT_WRITTEN'), (report['cases'], report['conversations'], report['status']))
        doc = cs.load_split(self.out, KB)
        self.assertEqual(('chat-v9', 'heldout', 'AI_AGENT_WRITTEN'), (doc['version'], doc['split'], doc['status']))
        self.assertIn('compile_heldout_v9.py', doc['note'])
        self.assertIn('chat-v9', cs.VERSIONS)
        self.assertEqual('chat-v9', v9.V9.name)

    def test_days_outside_the_window_are_refused(self):
        code, out = self.check(t5.full_rows())
        self.assertEqual(1, code)
        self.assertIn('a day must be from 04/01/2027 to 30/06/2027', out)

    def test_a_second_turn_under_its_own_case_id_is_refused(self):
        # Negative: a turn numbered 2 that opens a case of its own (the v9 merge fix) is refused, not compiled.
        rows = rows_in_2027()
        lone = dict(next(r for r in rows if r.get('nhom') == 'kien_thuc'), ma_ca='LONE-2', luot='2')
        code, out = self.check(rows + [lone])
        self.assertEqual(1, code)
        self.assertIn('LONE-2: turns must be numbered 1..n', out)

    def test_a_follow_up_code_on_a_single_knowledge_turn_is_refused(self):
        rows = rows_in_2027()
        row = next(r for r in rows if r.get('nhom') == 'kien_thuc')
        row['ma_hoi_tiep'] = row['ma_kien_thuc']
        code, out = self.check(rows)
        self.assertEqual(1, code)
        self.assertIn('columns not used by kien_thuc: ma_hoi_tiep', out)

    def test_notes_are_free_text_and_never_labels(self):
        rows = rows_in_2027()
        for r in rows:
            r['ghi_chu'] = 'ngan_sach=700000/ngay; hop_so=AUTO'
        self.src.write_bytes(t5.to_csv(rows))
        doc, _ = v9.build(self.src, 'x', '2026-12-08', KB, 'ai-agent')
        self.assertNotIn('700000', json.dumps(doc))

    def test_a_frozen_heldout_is_never_overwritten(self):
        self.src.write_bytes(t5.to_csv(rows_in_2027()))
        self.out.write_bytes(b'{"frozen": true}\n')
        with self.assertRaisesRegex(v5.HeldoutError, 'never overwritten'):
            v9.compile_heldout(self.src, self.out, 'x', '2026-12-08', 'ai-agent', KB)
        self.assertEqual(b'{"frozen": true}\n', self.out.read_bytes())


if __name__ == '__main__':
    unittest.main()
