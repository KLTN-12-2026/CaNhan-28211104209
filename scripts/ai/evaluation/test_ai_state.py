import datetime as dt
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import ai_state as st


def make_repo(root):
    ai = root / 'backend/src/main/java/com/carrental/modules/ai'
    ai.mkdir(parents=True)
    (ai / 'ChatService.java').write_bytes(b'class A {}\n')
    res = root / 'backend/src/main/resources'
    (res / 'ai').mkdir(parents=True)
    (res / 'ai/kdrive-knowledge.json').write_bytes(b'{"version":"v1"}\n')
    (res / 'application.yml').write_text(
        'app:\n  ai-chat-provider: ${AI_CHAT_PROVIDER:gemini}\n  gemini-api-key: ${GEMINI_API_KEY:}\n'
        '  gemini-chat-model: ${GEMINI_CHAT_MODEL:gemini-x}\n  other: 1\n', encoding='utf-8')
    return ai


class DriftTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.ai = make_repo(self.root)
        self.state = self.root / 'CURRENT_STATE.md'

    def test_config_keeps_ai_and_gemini_settings_but_never_the_key(self):
        cfg = st.fingerprint(self.root)['config']
        self.assertEqual(set(cfg), {'ai-chat-provider', 'gemini-chat-model'})

    def test_no_baseline_then_frozen_then_drift_on_source_or_model(self):
        now = st.fingerprint(self.root)
        self.assertEqual(st.compare(st.read_marker(self.state), now)[0], 'NO_BASELINE')
        self.state.write_text('# State\nbody\n', encoding='utf-8')
        st.write_marker(self.state, now, 'abc')
        self.assertIn('body', self.state.read_text(encoding='utf-8'))
        self.assertEqual(st.compare(st.read_marker(self.state), st.fingerprint(self.root)), ('FROZEN', []))
        (self.ai / 'ChatService.java').write_bytes(b'class B {}\n')
        status, changes = st.compare(st.read_marker(self.state), st.fingerprint(self.root))
        self.assertEqual((status, changes), ('DRIFT', ['source']))
        st.write_marker(self.state, st.fingerprint(self.root), 'def')
        yml = self.root / 'backend/src/main/resources/application.yml'
        yml.write_text(yml.read_text(encoding='utf-8').replace('gemini-x', 'gemini-y'), encoding='utf-8')
        status, changes = st.compare(st.read_marker(self.state), st.fingerprint(self.root))
        self.assertEqual(status, 'DRIFT')
        self.assertTrue(any('gemini-chat-model' in c and 'gemini-y' in c for c in changes))
        self.assertEqual(self.state.read_text(encoding='utf-8').count('ai-state:'), 1)

    def test_evaluation_tools_are_part_of_the_fingerprint(self):
        before = st.fingerprint(self.root)['fingerprint']
        scorer = self.root / 'scripts/ai/evaluation/chat_scoring.py'
        scorer.parent.mkdir(parents=True)
        scorer.write_bytes(b'x = 1\n')
        self.assertNotEqual(st.fingerprint(self.root)['fingerprint'], before)

    def test_a_line_ending_only_change_is_not_drift(self):
        before = st.fingerprint(self.root)['fingerprint']
        (self.ai / 'ChatService.java').write_bytes(b'class A {}\r\n')
        self.assertEqual(st.fingerprint(self.root)['fingerprint'], before)


class LedgerTest(unittest.TestCase):
    def setUp(self):
        self.path = Path(tempfile.mkdtemp()) / 'ledger.json'

    def at(self, iso):
        return dt.datetime.fromisoformat(iso)

    def test_reservations_add_up_per_pacific_day_and_refuse_past_the_cap(self):
        t = self.at('2026-12-16T03:00:00+00:00')  # 15/12 19:00 in Los Angeles
        self.assertEqual(st.reserve(self.path, 100, 'A', 150, t)[1], 100)
        with self.assertRaises(SystemExit) as e:
            st.reserve(self.path, 51, 'B', 150, t)
        self.assertIn('BUDGET_STOP', str(e.exception))
        self.assertEqual(st.reserve(self.path, 50, 'B', 150, t)[1], 150)
        nextday = self.at('2026-12-16T09:00:00+00:00')  # 16/12 01:00 in Los Angeles
        entry, total = st.reserve(self.path, 10, 'C', 150, nextday)
        self.assertEqual((entry['day'], total), ('2026-12-16', 10))
        days = [r['day'] for r in json.loads(self.path.read_text(encoding='utf-8'))['reservations']]
        self.assertEqual(days, ['2026-12-15', '2026-12-15', '2026-12-16'])

    def test_pacific_day_follows_daylight_saving(self):
        self.assertEqual(st.pacific_day(self.at('2026-07-01T06:59:00+00:00')), '2026-06-30')
        self.assertEqual(st.pacific_day(self.at('2026-07-01T07:00:00+00:00')), '2026-07-01')
        self.assertEqual(st.pacific_day(self.at('2026-12-01T07:59:00+00:00')), '2026-11-30')

    def test_minutes_to_pacific_midnight(self):
        self.assertEqual(st.minutes_to_pacific_midnight(self.at('2026-12-16T07:30:00+00:00')), 30)  # 23:30 PST
        self.assertEqual(st.minutes_to_pacific_midnight(self.at('2026-07-01T06:00:00+00:00')), 60)  # 23:00 PDT

    def test_bad_requests_or_purpose_are_refused_and_nothing_written(self):
        for n, purpose in ((0, 'A'), (-3, 'A'), (5, ''), (5, 'has space'), (5, 'x' * 61)):
            with self.assertRaises(SystemExit):
                st.reserve(self.path, n, purpose)
        self.assertFalse(self.path.exists())

    def test_malformed_ledger_is_not_overwritten(self):
        self.path.write_text('{"reservations": 3}', encoding='utf-8')
        with self.assertRaises(SystemExit):
            st.reserve(self.path, 1, 'A')
        self.assertEqual(self.path.read_text(encoding='utf-8'), '{"reservations": 3}')


if __name__ == '__main__':
    unittest.main()
