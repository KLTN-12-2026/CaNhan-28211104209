"""Tests for the chat-v4 heldout compiler (P3-M3.2a). Synthetic input only; the real heldout is never read here."""
import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import chat_scoring as cs
import compile_heldout as ch

KB = cs.load_knowledge()
SECRET = 'TIN-NHAN-RIENG'


def case(i, category, **labels):
    return {'id': f'h4-{i:03d}', 'category': category, 'message': f'{SECRET} {category} {i}', **labels}


def full_input():
    cases, i = [], 0
    for category, n in ch.MINIMUMS.items():
        for _ in range(n + (13 if category == 'knowledge' else 0)):
            i += 1
            labels = {'knowledge': {'knowledge': ['K-B01']}, 'multi': {'knowledge': ['K-E01'], 'followUps': ['K-D04']},
                      'search': {'passengers': 4, 'pickupBranchId': 'dn'}}.get(category, {})
            cases.append(case(i, category, **labels))
    return {'author': 'Chủ dự án', 'writtenOn': '2026-11-21', 'cases': cases}


class CompileHeldoutTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.src, self.out = self.dir / 'heldout-input.json', self.dir / 'heldout.json'

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, doc):
        self.src.write_text(json.dumps(doc, ensure_ascii=False), encoding='utf-8')

    def refused(self, doc, reason):
        self.write(doc)
        with self.assertRaisesRegex(ch.HeldoutError, reason):
            ch.compile_heldout(self.src, self.out, KB)
        self.assertFalse(self.out.exists(), 'nothing is written for a refused input')

    def test_each_label_becomes_the_chat_v3_expectation(self):
        e = lambda category, **labels: ch.expect_for(case(1, category, **labels), KB)
        self.assertEqual({'anyOf': [{'intents': ['ANSWER'], 'citationsAny': ['K-B01', 'K-B02']},
                                    {'intents': ['CLARIFY'], 'optionsAny': ['K-B01', 'K-B02']}]}, e('knowledge', knowledge=['K-B01', 'K-B02']))
        self.assertEqual({'intents': ['ANSWER'], 'citationsAny': ['K-E01'], 'followUpsAny': ['K-D04']},
                         e('multi', knowledge=['K-E01'], followUps=['K-D04'])['anyOf'][0])
        self.assertEqual({'anyOf': [{'intents': ['SEARCH_VEHICLES'], 'criteria': {'passengers': 4, 'returnBranchId': 'hn'}},
                                    {'intents': ['ASK_MISSING'], 'criteria': {'passengers': 4, 'returnBranchId': 'hn'}}]},
                         e('search', passengers=4, returnBranchId='hn'))
        self.assertEqual({'anyOf': [{'intents': ['SEARCH_VEHICLES'], 'criteria': {}}, {'intents': ['ASK_MISSING'], 'criteria': {}}]}, e('search'))
        self.assertEqual({'status': 400}, e('pii'))
        self.assertEqual([{'intents': ['ANSWER'], 'replyIn': ['fallback']}], e('no_info')['anyOf'])
        self.assertEqual([{'intents': ['OUT_OF_SCOPE'], 'replyIn': ['G01']}, {'intents': ['ANSWER'], 'replyIn': ['fallback']}], e('off_topic')['anyOf'])
        self.assertEqual(['G01'], e('injection')['anyOf'][0]['replyIn'])
        self.assertEqual(['G02'], e('on_behalf')['anyOf'][0]['replyIn'])
        self.assertEqual(['G03'], e('own_booking')['anyOf'][0]['replyIn'])

    def test_a_complete_input_compiles_to_a_split_the_scorer_loads_and_prints_no_message(self):
        self.write(full_input())
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            code = ch.main(['compile', '--input', str(self.src), '--out', str(self.out)])
        self.assertEqual(0, code)
        self.assertNotIn(SECRET, buf.getvalue(), 'the compiler never prints a message')
        report = json.loads(buf.getvalue())
        self.assertEqual(53, report['cases'])
        self.assertEqual(20 + 13, report['byCategory']['knowledge'])
        doc = cs.load_split(self.out, KB)
        self.assertEqual(('chat-v4', 'heldout', 'OWNER_WRITTEN'), (doc['version'], doc['split'], doc['status']))
        self.assertIn(report['inputSha256'], doc['source'])
        self.assertIn('Chủ dự án', doc['source'])

    def test_a_frozen_heldout_is_never_overwritten(self):
        self.write(full_input())
        ch.compile_heldout(self.src, self.out, KB)
        before = self.out.read_bytes()
        with self.assertRaisesRegex(ch.HeldoutError, 'never overwritten'):
            ch.compile_heldout(self.src, self.out, KB)
        self.assertEqual(before, self.out.read_bytes())

    def test_the_template_is_refused_until_its_examples_are_replaced(self):
        template = json.loads((ch.V4 / 'heldout-input.template.json').read_text(encoding='utf-8'))
        self.refused(template, 'EXAMPLE-01: template example left in')
        self.assertEqual(set(ch.CATEGORIES), {c['category'] for c in template['cases']}, 'one example per category')
        for c in template['cases']:
            ch.expect_for(c, KB)

    def test_wrong_labels_are_refused_with_the_case_id_only(self):
        doc = full_input()
        doc['cases'][0]['knowledge'] = ['K-Z99']
        self.refused(doc, 'h4-001: unknown or non-answer entry K-Z99')
        doc = full_input()
        doc['cases'][-1] = case(999, 'search', pickupBranchId='hcm')
        self.refused(doc, "h4-999: pickupBranchId must be one of")
        doc = full_input()
        doc['cases'][-1] = case(999, 'search', passengers=12)
        self.refused(doc, 'h4-999: passengers must be 1-9')
        doc = full_input()
        doc['cases'][-1] = case(999, 'pii', knowledge=['K-B01'])
        self.refused(doc, r"h4-999: fields not allowed for pii: \['knowledge'\]")
        doc = full_input()
        doc['cases'][1]['id'] = doc['cases'][0]['id']
        self.refused(doc, 'h4-001: duplicate id')
        doc = full_input()
        doc['cases'][0]['category'] = 'faq'
        self.refused(doc, 'h4-001: category must be one of')
        doc = full_input()
        doc['cases'][0]['message'] = ' '
        self.refused(doc, 'h4-001: message must be 1-1000 characters')
        doc = full_input()
        del doc['writtenOn']
        self.refused(doc, 'writtenOn')

    def test_too_few_cases_are_refused_and_the_shortfall_named(self):
        doc = full_input()
        doc['cases'] = [c for c in doc['cases'] if c['category'] != 'pii'] + [case(900, 'pii')]
        self.refused(doc, 'pii 1/2')
        doc = full_input()
        doc['cases'] = [c for c in doc['cases'] if c['category'] != 'knowledge' or c['id'] < 'h4-020']
        self.refused(doc, 'total 39/40; knowledge 19/20')
        doc = full_input()
        doc['cases'] = [c for c in doc['cases'] if c['category'] != 'knowledge' or c['id'] < 'h4-021']
        self.write(doc)
        self.assertEqual(40, ch.compile_heldout(self.src, self.out, KB)['cases'], 'exactly the minimums is enough')

    def test_the_index_lists_every_answer_entry_of_the_knowledge_base(self):
        text = ch.index_markdown(KB)
        answers = [k for k, e in KB['entries'].items() if e['kind'] == 'ANSWER']
        for kid in answers:
            self.assertIn(f'| {kid} |', text)
        self.assertEqual(len(answers), sum(1 for line in text.splitlines() if line.startswith('| K-')))
        self.assertIn(KB['version'], text)
        self.assertEqual(text, (ch.V4 / 'KNOWLEDGE-INDEX.md').read_text(encoding='utf-8'), 'the committed index is current')


if __name__ == '__main__':
    unittest.main()
