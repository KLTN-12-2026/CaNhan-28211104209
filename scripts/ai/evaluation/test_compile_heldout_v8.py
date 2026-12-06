"""Tests for the chat-v8 heldout compiler (writer pack). Synthetic input only; no heldout is ever read here."""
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
import compile_heldout_v8 as v8
import test_compile_heldout_v5 as t5  # the synthetic rows only; its tests are not collected here

KB = cs.load_knowledge()
MOVE = {'20/12/2026': '11/01/2027', '23/12/2026': '14/01/2027'}


def rows_in_2027():
    """The v5 synthetic rows with their December days moved into the chat-v8 window."""
    rows = t5.full_rows()
    for r in rows:
        for column in ('ngay_nhan', 'ngay_tra'):
            if r.get(column):
                r[column] = MOVE[r[column]]
    return rows


class CompileHeldoutV8Tests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.src, self.out = self.dir / 'heldout-input.csv', self.dir / 'heldout.json'

    def tearDown(self):
        self.tmp.cleanup()

    def refused(self, rows, reason):
        self.src.write_bytes(t5.to_csv(rows))
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v8.main(['check', '--input', str(self.src), '--author', 'x', '--written-on', '2026-12-10',
                            '--writer', 'outside'])
        self.assertEqual(1, code)
        self.assertIn(reason, report.getvalue())
        self.assertNotIn(t5.SECRET, report.getvalue(), 'a refusal never shows a message')

    def test_a_full_outside_input_compiles_into_a_loadable_chat_v8_split(self):
        self.src.write_bytes(t5.to_csv(rows_in_2027()))
        report = v8.compile_heldout(self.src, self.out, 'Người ngoài', '2026-12-10', 'outside', KB)
        self.assertEqual((30, 8, 'OUTSIDE_WRITTEN'), (report['cases'], report['conversations'], report['status']))
        doc = cs.load_split(self.out, KB)
        self.assertEqual(('chat-v8', 'heldout', 'OUTSIDE_WRITTEN'), (doc['version'], doc['split'], doc['status']))
        self.assertEqual(KB['version'], doc['knowledgeVersion'])
        self.assertIn('compile_heldout_v8.py', doc['note'])
        self.assertNotIn(t5.SECRET, json.dumps(report), 'the report holds counts and hashes only')
        self.assertIn('chat-v8', cs.VERSIONS)
        search = [t['expect'] for c in doc['cases'] for t in c['turns'] if 'pickupDate' in json.dumps(t['expect'])]
        self.assertIn('2027-01-11', json.dumps(search))

    def test_days_must_fall_in_the_v8_window(self):
        # Negative: the December days that v5/v6 accept are refused here, as are days after the window.
        self.refused(t5.full_rows(), 'a day must be from 04/01/2027 to 30/06/2027')
        late = rows_in_2027()
        for r in late:
            if r.get('ngay_tra'):
                r['ngay_tra'] = '01/07/2027'
        self.refused(late, 'a day must be from 04/01/2027 to 30/06/2027')

    def test_the_v5_and_v6_windows_are_unchanged(self):
        self.src.write_bytes(t5.to_csv(t5.full_rows()))
        self.assertEqual(30, v6.compile_heldout(self.src, self.out, 'Người ngoài', '2026-12-02', 'outside', KB)['cases'])
        self.assertEqual((v5.EARLIEST.isoformat(), v5.LATEST.isoformat()), ('2026-12-10', '2027-06-30'))
        with self.assertRaisesRegex(v5.HeldoutError, 'from 10/12/2026'):
            v5.build(self._write(rows_in_2027(), '01/12/2026'), 'x', '2026-12-02', KB, 'outside')

    def _write(self, rows, first_day):
        for r in rows:
            if r.get('ngay_nhan'):
                r['ngay_nhan'] = first_day
                break
        p = self.dir / 'early.csv'
        p.write_bytes(t5.to_csv(rows))
        return p

    def test_a_frozen_heldout_is_never_overwritten(self):
        self.src.write_bytes(t5.to_csv(rows_in_2027()))
        self.out.write_bytes(b'{"frozen": true}\n')
        with self.assertRaisesRegex(v5.HeldoutError, 'never overwritten'):
            v8.compile_heldout(self.src, self.out, 'Người ngoài', '2026-12-10', 'outside', KB)
        self.assertEqual(b'{"frozen": true}\n', self.out.read_bytes())

    def test_the_v8_template_is_refused_until_its_examples_are_replaced(self):
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v8.main(['check', '--input', str(v8.V8 / 'heldout-input.template.csv'), '--author', 'x',
                            '--written-on', '2026-12-10', '--writer', 'outside'])
        self.assertEqual(1, code)
        self.assertIn('template example left in', report.getvalue())

    def test_the_template_examples_use_days_in_the_window(self):
        rows = v5.read_rows((v8.V8 / 'heldout-input.template.csv').read_bytes())
        days = [r[c] for r in rows for c in ('ngay_nhan', 'ngay_tra') if r.get(c)]
        self.assertTrue(days)
        for d in days:
            v5.day(d, 'template', v8.WINDOW)

    def test_defaults_and_cli_check_use_v8_without_writing(self):
        self.assertEqual('chat-v8', v8.V8.name)
        self.src.write_bytes(t5.to_csv(rows_in_2027()))
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v8.main(['check', '--input', str(self.src), '--author', 'x',
                            '--written-on', '2026-12-05', '--writer', 'ai-agent'])
        self.assertEqual(0, code)
        self.assertEqual('AI_AGENT_WRITTEN', json.loads(report.getvalue())['status'])
        self.assertFalse(self.out.exists())
        self.assertNotIn(t5.SECRET, report.getvalue())

    def test_boundary_days_compile_and_adjacent_days_are_refused(self):
        for column in ('ngay_nhan', 'ngay_tra'):
            for invalid in ('03/01/2027', '01/07/2027'):
                with self.subTest(column=column, invalid=invalid):
                    rows = rows_in_2027()
                    row = next(r for r in rows if r.get('nhom') == 'tim_xe')
                    row['ngay_nhan'] = row['ngay_tra'] = ''
                    row[column] = invalid
                    self.refused(rows, 'a day must be from 04/01/2027 to 30/06/2027')
        rows = rows_in_2027()
        for r in rows:
            if r.get('ngay_nhan'):
                r['ngay_nhan'] = '04/01/2027'
            if r.get('ngay_tra'):
                r['ngay_tra'] = '30/06/2027'
        self.src.write_bytes(t5.to_csv(rows))
        doc, _ = v8.build(self.src, 'x', '2026-12-05', KB, 'ai-agent')
        criteria = [t['expect']['anyOf'][0]['criteria'] for c in doc['cases'] for t in c['turns']
                    if 'criteria' in t['expect'].get('anyOf', [{}])[0]]
        self.assertTrue(any(c.get('pickupDate') == '2027-01-04' for c in criteria))
        self.assertTrue(any(c.get('returnDate') == '2027-06-30' for c in criteria))

    def test_the_code_table_prints_every_answer_whole_from_the_current_knowledge(self):
        text = v8.index_markdown(KB)
        answers = {k: e for k, e in KB['entries'].items() if e['kind'] == 'ANSWER'}
        self.assertEqual(len(answers), text.count('\n| K-'))
        self.assertNotIn(' …', text)
        self.assertIn(KB['version'], text)
        self.assertIn('compile_heldout_v8.py index', text)
        self.assertEqual(text, (v8.V8 / 'KNOWLEDGE-INDEX.md').read_text(encoding='utf-8'), 'the committed index is current')

    def test_live_help_documents_website_branch_names_for_v8(self):
        import run_chat_live
        output = io.StringIO()
        with contextlib.redirect_stdout(output), self.assertRaises(SystemExit) as result:
            run_chat_live.main(['--help'])
        self.assertEqual(0, result.exception.code)
        self.assertIn('website for chat-v6/v7/v8', output.getvalue())

    def test_the_writer_guide_states_the_v8_window(self):
        guide = (v8.V8 / 'HUONG-DAN-NGUOI-VIET.md').read_text(encoding='utf-8')
        self.assertIn('04/01/2027 – 30/06/2027', guide)
        self.assertNotIn('10/12/2026', guide)
        self.assertIn('trước 04/01/2027', guide)
        self.assertIn('một mẫu xe cụ thể', guide)
        self.assertIn('KDrive không có', guide)
        self.assertIn('mới biết ngày nhận', guide)
        self.assertNotIn('Trợ lý nên |', guide)


if __name__ == '__main__':
    unittest.main()
