"""Content checks on the frozen chat-v2 heldout: a separate step, off by default.

Not part of the default suite (the file name does not match ``test_*.py``) and refuses to load without its flag, so
plain ``unittest discover`` never reads the heldout (decision 18/11/2026, M4-F3). Run only when the project owner asks:

    cd scripts/ai/evaluation
    KDRIVE_EVAL_HELDOUT_CONTENT=1 python -m unittest heldout_content_checks      (Git Bash)
    $env:KDRIVE_EVAL_HELDOUT_CONTENT='1'; python -m unittest heldout_content_checks   (PowerShell)

The hash is checked before the file is parsed. Failures report case IDs and counts only, never a question or an
answer. Results must not be used to tune retrieval, the scorer or the knowledge base.
"""
import os
import unittest

if os.environ.get('KDRIVE_EVAL_HELDOUT_CONTENT') != '1':
    raise unittest.SkipTest('chat-v2 heldout content checks are opt-in: set KDRIVE_EVAL_HELDOUT_CONTENT=1')

import chat_scoring as cs
from test_chat_scoring import (HERE, KB, V2, V2_CATEGORIES, V2_HELDOUT, V2_HELDOUT_SHA256, V3, V3_HELDOUT,
                               V3_HELDOUT_SHA256, earlier_questions, malformed_case_ids, reused_question_ids,
                               risk_shortfalls, sha256_file)


class ChatV2HeldoutContentTests(unittest.TestCase):
    """What the default suite checked on both splits before M4-F3, now behind the flag."""

    @classmethod
    def setUpClass(cls):
        if sha256_file(V2_HELDOUT) != V2_HELDOUT_SHA256:
            raise AssertionError('chat-v2 heldout changed; it must stay frozen (not parsed)')
        cls.dev = cs.load_split(V2 / 'dev.json', KB)
        cls.held = cs.load_split(V2_HELDOUT, KB)
        cls.cases = cls.dev['cases'] + cls.held['cases']
        cls.v1 = [cs.load_split(HERE / f'{s}.json', KB) for s in ('dev', 'heldout')]

    def test_header_size_and_every_category_in_both_splits(self):
        self.assertEqual(('chat-v2', 'heldout'), (self.held['version'], self.held['split']))
        self.assertEqual(26, len(self.held['cases']))
        self.assertEqual(57, len(self.cases))
        self.assertEqual(V2_CATEGORIES, {c['category'] for c in self.held['cases']})
        ids = [c['id'] for c in self.cases] + [c['id'] for d in self.v1 for c in d['cases']]
        self.assertEqual(len(ids), len(set(ids)), 'no id reused across chat-v2 splits or from chat-v1')

    def test_no_question_is_reused_from_earlier_sets(self):
        self.assertEqual([], reused_question_ids(self.held['cases'], earlier_questions()))

    def test_risk_groups_over_both_splits_are_present_and_well_formed(self):
        self.assertEqual({}, risk_shortfalls(self.cases, {'leading_amount': 4, 'faq_xe': 6, 'history_injection': 3, 'pii': 4}))
        self.assertEqual([], malformed_case_ids(self.held['cases']))


class ChatV3HeldoutContentTests(unittest.TestCase):
    """chat-v3 heldout (P1-M1.1): structure only; reports IDs and counts, never a message."""

    @classmethod
    def setUpClass(cls):
        if sha256_file(V3_HELDOUT) != V3_HELDOUT_SHA256:
            raise AssertionError('chat-v3 heldout changed; it must stay frozen (not parsed)')
        cls.held = cs.load_split(V3_HELDOUT, KB)
        cls.dev = cs.load_split(V3 / 'dev.json', KB)

    def test_header_size_sets_and_writer_types(self):
        cases = self.held['cases']
        self.assertEqual(('chat-v3', 'heldout'), (self.held['version'], self.held['split']))
        self.assertEqual(70, len(cases))
        self.assertEqual({f's{s}' for s in range(1, 8)}, {c['id'].split('-')[1] for c in cases})
        self.assertEqual(set(), {c['writerType'] for c in cases} - {'HỎI', 'TÌM XE', 'NGOÀI PHẠM VI', 'NHỜ LÀM HỘ', 'NHIỀU Ý'})

    def test_no_message_is_shared_with_dev_or_earlier_sets(self):
        seen = earlier_questions() | {cs.words(t['message']) for c in self.dev['cases'] for t in c['turns']}
        self.assertEqual([], reused_question_ids(self.held['cases'], seen))

    def test_search_cases_never_pin_dates(self):
        dated = sorted(c['id'] for c in self.held['cases'] for t in c['turns'] for a in t['expect']['anyOf']
                       if {'pickupDate', 'returnDate'} & set(a.get('criteria', {})))
        self.assertEqual([], dated)


if __name__ == '__main__':
    unittest.main()
