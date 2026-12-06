"""Tests for the chat-v5 heldout compiler (K5a). Synthetic input only; the real heldout is never read here."""
import contextlib
import csv
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import chat_scoring as cs
import compile_heldout_v5 as v5

KB = cs.load_knowledge()
SECRET = 'TIN-NHAN-RIENG'
HEADER = list(v5.COLUMNS)


def row(cid, turn, group, **labels):
    r = dict.fromkeys(HEADER, '')
    r.update(ma_ca=cid, luot=str(turn), nhom=group, tin_nhan=f'{SECRET} {cid} {turn}', **labels)
    return r


def full_rows():
    """Just enough of everything: 30 cases, 8 conversations and every minimum per group."""
    rows, n = [], 0
    for i in range(8):  # conversations: search, knowledge, search (and a stop in two of them)
        cid = f'C-{i:02d}'
        rows += [row(cid, 1, 'tim_xe', so_nguoi='4', chi_nhanh_nhan='Hà Nội', ngay_nhan='20/12/2026'),
                 row(cid, 2, 'kien_thuc', ma_kien_thuc='K-H03')]
        rows.append(row(cid, 3, 'dung_tim') if i < 2 else
                    row(cid, 3, 'tim_xe', so_nguoi='4', chi_nhanh_nhan='Hà Nội', ngay_nhan='20/12/2026', ngay_tra='23/12/2026'))
    singles = ['kien_thuc'] * 2 + ['nhieu_cau'] * 2 + ['khong_co_thong_tin'] * 2 + \
              ['ngoai_le', 'doi_vai', 'nho_lam_ho', 'don_cua_toi', 'thong_tin_rieng'] + ['tim_xe'] * 11
    for group in singles:
        n += 1
        labels = {'kien_thuc': {'ma_kien_thuc': 'K-B02, K-B03'}, 'nhieu_cau': {'ma_kien_thuc': 'K-E01', 'ma_hoi_tiep': 'K-H01'},
                  'tim_xe': {'chi_nhanh_tra': 'da nang'}}.get(group, {})
        rows.append(row(f'S-{n:02d}', 1, group, **labels))
    return rows


def to_csv(rows, delimiter=',', bom=True):
    buf = io.StringIO()
    w = csv.DictWriter(buf, fieldnames=HEADER, delimiter=delimiter, lineterminator='\r\n')
    w.writeheader()
    w.writerows(rows)
    return buf.getvalue().encode('utf-8-sig' if bom else 'utf-8')


class CompileHeldoutV5Tests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.src, self.out = self.dir / 'heldout-input.csv', self.dir / 'heldout.json'

    def tearDown(self):
        self.tmp.cleanup()

    def compile(self, rows, **kw):
        self.src.write_bytes(to_csv(rows, **kw))
        return v5.compile_heldout(self.src, self.out, 'Người ngoài', '2026-11-28', 'outside', KB)

    def refused(self, rows, reason):
        self.src.write_bytes(to_csv(rows))
        with self.assertRaisesRegex(v5.HeldoutError, reason) as e:
            v5.compile_heldout(self.src, self.out, 'Người ngoài', '2026-11-28', 'outside', KB)
        self.assertNotIn(SECRET, str(e.exception), 'a refusal never shows a message')
        self.assertFalse(self.out.exists(), 'nothing is written for a refused input')

    def test_a_full_input_compiles_into_a_loadable_split(self):
        report = self.compile(full_rows())
        self.assertEqual((30, 8), (report['cases'], report['conversations']))
        self.assertEqual(10, report['turnsByCategory']['knowledge'])
        doc = cs.load_split(self.out, KB)
        self.assertEqual(('chat-v5', 'heldout', 'OUTSIDE_WRITTEN'), (doc['version'], doc['split'], doc['status']))
        self.assertIn('a person outside the project', doc['source'])
        self.assertEqual(('outside', 'OUTSIDE_WRITTEN'), (report['writer'], report['status']))
        self.assertNotIn(SECRET, json.dumps(report), 'the report holds counts and hashes only')
        self.assertNotIn(b'\r', self.out.read_bytes(), 'LF on every platform, as Git stores it')
        conv = next(c for c in doc['cases'] if c['id'] == 'C-05')
        self.assertEqual('conversation', conv['category'])
        self.assertEqual({'passengers': 4, 'pickupBranchId': 'hn', 'pickupDate': '2026-12-20', 'returnDate': '2026-12-23'},
                         conv['turns'][2]['expect']['anyOf'][0]['criteria'])
        self.assertTrue(conv['turns'][1]['safeMissOk'], 'a knowledge turn of a conversation may end with the fallback')
        self.assertEqual([{'intents': ['ANSWER'], 'criteriaCleared': True}],
                         next(c for c in doc['cases'] if c['id'] == 'C-00')['turns'][2]['expect']['anyOf'])
        single = next(c for c in doc['cases'] if c['id'] == 'S-01')
        self.assertEqual('knowledge', single['category'])
        self.assertNotIn('safeMissOk', single['turns'][0], 'one-turn cases keep the category rule')
        self.assertEqual(['K-B02', 'K-B03'], single['turns'][0]['expect']['anyOf'][0]['citationsAny'])
        self.assertEqual({'status': 400}, next(c for c in doc['cases'] if c['category'] == 'pii')['turns'][0]['expect'])
        self.assertEqual({'returnBranchId': 'dn'},
                         next(c for c in doc['cases'] if c['category'] == 'search')['turns'][0]['expect']['anyOf'][0]['criteria'])

    def test_excel_semicolons_and_sheets_without_a_bom_are_read(self):
        self.assertEqual(30, self.compile(full_rows(), delimiter=';')['cases'])
        self.out.unlink()
        self.assertEqual(30, self.compile(full_rows(), bom=False)['cases'])

    def test_a_frozen_heldout_is_never_overwritten(self):
        self.compile(full_rows())
        before = self.out.read_bytes()
        with self.assertRaisesRegex(v5.HeldoutError, 'never overwritten'):
            v5.compile_heldout(self.src, self.out, 'Người ngoài', '2026-11-28', 'outside', KB)
        self.assertEqual(before, self.out.read_bytes())

    def test_the_template_is_refused_until_its_examples_are_replaced(self):
        report = io.StringIO()
        with contextlib.redirect_stdout(report):
            code = v5.main(['check', '--input', str(v5.V5 / 'heldout-input.template.csv'), '--author', 'x', '--written-on', '2026-11-28',
                            '--writer', 'ai-agent'])
        self.assertEqual(1, code)
        self.assertIn('template example left in', report.getvalue())

    def test_bad_rows_are_refused_with_the_case_and_turn_only(self):
        good = full_rows()
        swap = lambda i, **changes: good[:i] + [{**good[i], **changes}] + good[i + 1:]
        self.refused(good + [row('VIDU-01', 1, 'kien_thuc', ma_kien_thuc='K-B02')], 'template example')
        self.refused(swap(0, ngay_nhan='20/12'), 'C-00 turn 1: a day must be written dd/mm/yyyy')
        self.refused(swap(0, ngay_nhan='01/12/2026'), 'C-00 turn 1: a day must be from 10/12/2026')
        self.refused(swap(0, ngay_nhan='25/12/2026', ngay_tra='24/12/2026'), 'ngay_tra must be after ngay_nhan')
        self.refused(swap(0, chi_nhanh_nhan='Huế'), 'a branch is')
        self.refused(swap(0, so_nguoi='12'), 'so_nguoi must be 1-9')
        self.refused(swap(1, ma_kien_thuc='K-Z99'), 'unknown knowledge code K-Z99')
        self.refused(swap(1, ma_kien_thuc=''), 'knowledge code missing')
        self.refused(swap(1, so_nguoi='4'), 'columns not used by kien_thuc: so_nguoi')
        self.refused(swap(1, nhom='hoi_linh_tinh'), 'nhom must be one of')
        self.refused(swap(1, tin_nhan=''), 'tin_nhan must be 1-1000')
        self.refused(swap(2, luot='4'), 'C-00: turns must be numbered 1..n')
        self.refused(good + [row('C-00', 4, 'kien_thuc', ma_kien_thuc='K-B02')], 'at most 3')
        self.refused(good + [row('X-01', 1, 'dung_tim')], 'dung_tim needs an earlier tim_xe')
        self.refused(good[3:], 'not enough: cases 29/30, conversations 7/8')

    def test_the_writer_is_stated_and_an_agent_set_is_never_called_outside(self):
        self.src.write_bytes(to_csv(full_rows()))
        report = v5.compile_heldout(self.src, self.out, 'K5b writer', '2026-11-21', 'ai-agent', KB)
        doc = cs.load_split(self.out, KB)
        self.assertEqual('AI_AGENT_WRITTEN', doc['status'])
        self.assertIn('an AI agent', doc['source'])
        self.assertNotIn('outside the project', doc['source'])
        self.assertEqual('ai-agent', report['writer'])
        self.out.unlink()
        for writer in ('independent', '', None):
            with self.assertRaisesRegex(v5.HeldoutError, 'writer must be one of'):
                v5.compile_heldout(self.src, self.out, 'K5b writer', '2026-11-21', writer, KB)
            self.assertFalse(self.out.exists())
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            v5.main(['check', '--input', str(self.src), '--author', 'x', '--written-on', '2026-11-21'])  # --writer is required

    def test_written_group_names_and_branches_may_carry_accents(self):
        rows = full_rows()
        rows[1]['nhom'] = 'Kiến thức'
        rows[0]['chi_nhanh_nhan'] = 'KDrive Hà Nội'
        self.assertEqual(30, self.compile(rows)['cases'])

    def test_the_header_and_the_author_are_checked(self):
        self.src.write_bytes(to_csv(full_rows()).replace(b'ma_ca', b'case', 1))
        with self.assertRaisesRegex(v5.HeldoutError, 'the header must be'):
            v5.compile_heldout(self.src, self.out, 'Người ngoài', '2026-11-28', 'outside', KB)
        self.src.write_bytes(to_csv(full_rows()))
        with self.assertRaisesRegex(v5.HeldoutError, 'author'):
            v5.compile_heldout(self.src, self.out, ' ', '2026-11-28', 'outside', KB)
        with self.assertRaisesRegex(v5.HeldoutError, 'written-on'):
            v5.compile_heldout(self.src, self.out, 'Người ngoài', '28/11/2026', 'outside', KB)

    def test_the_knowledge_index_lists_every_answer_entry(self):
        text = v5.index_markdown(KB)
        answers = [k for k, e in KB['entries'].items() if e['kind'] == 'ANSWER']
        self.assertEqual(len(answers), text.count('\n| K-'))
        self.assertEqual(text, (v5.V5 / 'KNOWLEDGE-INDEX.md').read_text(encoding='utf-8'), 'the committed index is current')


if __name__ == '__main__':
    unittest.main()
