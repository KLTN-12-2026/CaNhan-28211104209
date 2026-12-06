"""Tests for the per-stage latency summary. Synthetic reports only; no model is called."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import chat_timing_summary as ts


def timing(intent='ANSWER', status=200, model=True, direct=False, total=5000, model_ms=4500, load=50, search=None):
    usage = None if not model else {'totalMs': model_ms - 100, 'loadMs': load, 'promptTokens': 1800, 'promptMs': 2000,
                                    'outputTokens': 60, 'outputMs': 2300}
    return {'intent': intent if status == 200 else None, 'status': status, 'modelCalled': model,
            'answeredWithoutModel': direct, 'retrieveMs': 2, 'branchesMs': 1, 'branchReads': 1,
            'modelMs': model_ms if model else None, 'usage': usage, 'searchMs': search, 'totalMs': total}


def report(*timings, untimed=0):
    turns = [{'status': 200, 'timing': t} for t in timings] + [{'status': 'TIMEOUT'}] * untimed
    return {'model': 'qwen3:8b', 'split': 'dev', 'warmup': {'timing': timing(total=99999)}, 'cases': [{'id': 'c', 'turns': turns}]}


class TimingSummaryTests(unittest.TestCase):
    def test_turns_are_grouped_by_what_the_backend_did(self):
        s = ts.summarize(report(timing(), timing('OUT_OF_SCOPE'), timing('ASK_MISSING', search=40),
                                timing('SEARCH_VEHICLES', direct=True, model=False, total=300, search=250),
                                timing('OUT_OF_SCOPE', model=False, total=5), timing(status=503, total=60000)))
        self.assertEqual({'FAQ': 2, 'SEARCH': 1, 'DIRECT': 1, 'NO_MODEL': 1, 'ERROR': 1},
                         {k: g['turns'] for k, g in s['groups'].items()})
        self.assertEqual(6, s['turnsWithTiming'])

    def test_the_warmup_and_untimed_turns_are_left_out(self):
        s = ts.summarize(report(timing(total=4000), untimed=2))
        self.assertEqual(1, s['turnsWithTiming'])
        self.assertEqual(2, s['turnsWithoutTiming'])
        self.assertEqual(4000, s['groups']['FAQ']['stages']['totalMs']['max'], 'the 99999 ms warm-up is not counted')

    def test_cold_calls_are_counted_and_excluded_from_the_target(self):
        s = ts.summarize(report(timing(total=40000, load=8000), *[timing(total=6000 + i) for i in range(19)]))
        faq = s['groups']['FAQ']
        self.assertEqual(1, faq['cold'])
        self.assertEqual(19, faq['warmTotalMs']['n'])
        self.assertEqual(40000, faq['stages']['totalMs']['max'], 'all turns stay in the stage figures')
        self.assertTrue(faq['target']['met'])
        self.assertFalse(faq['target']['enoughSamples'], '19 warm turns are fewer than the minimum')

    def test_a_slow_search_misses_its_target_and_percentiles_are_nearest_rank(self):
        s = ts.summarize(report(*[timing('ASK_MISSING', total=t, search=30) for t in (10000, 20000, 31000, 35000)]))
        target = s['groups']['SEARCH']['target']
        self.assertEqual(35000, target['warmP95Ms'])
        self.assertFalse(target['met'])
        self.assertEqual(20000, s['groups']['SEARCH']['stages']['totalMs']['p50'])
        self.assertEqual({'n': 4, 'p50': 1800, 'p95': 1800, 'max': 1800}, s['groups']['SEARCH']['ollama']['promptTokens'])

    def test_missing_figures_are_skipped_not_zeroed(self):
        t = timing()
        t['usage'] = {'totalMs': None, 'loadMs': None, 'promptTokens': None, 'promptMs': None, 'outputTokens': None, 'outputMs': None}
        s = ts.summarize(report(t))
        self.assertEqual({'n': 0, 'p50': None, 'p95': None, 'max': None}, s['groups']['FAQ']['ollama']['promptMs'])
        self.assertEqual(0, s['groups']['FAQ']['cold'])

    def test_cli_never_overwrites_an_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, out = Path(tmp) / 'r.json', Path(tmp) / 's.json'
            src.write_text(json.dumps(report(timing())), encoding='utf-8')
            ts.main([str(src), '--out', str(out)])
            self.assertIn('FAQ', json.loads(out.read_text(encoding='utf-8'))['groups'])
            with self.assertRaises(SystemExit):
                ts.main([str(src), '--out', str(out)])

    # P3-M3.1: the approved thresholds, read from latency-thresholds.json.
    def test_the_approved_thresholds_are_the_ones_the_owner_chose(self):
        t = ts.load_thresholds()
        self.assertEqual({'FAQ': {'p50Ms': 12000, 'p95Ms': 25000}, 'SEARCH': {'p50Ms': 18000, 'p95Ms': 25000}}, t['chat'])
        self.assertEqual(60000, t['itinerary']['previewMaxMs'])
        self.assertEqual(20, t['minSamples'])

    def test_a_group_under_its_p95_but_over_its_p50_misses_the_target(self):
        s = ts.summarize(report(*[timing(total=13000) for _ in range(20)]))
        target = s['groups']['FAQ']['target']
        self.assertEqual((13000, 13000, 12000, 25000), (target['warmP50Ms'], target['warmP95Ms'], target['p50Ms'], target['p95Ms']))
        self.assertFalse(target['met'], 'p50 13 s is over the approved 12 s')
        self.assertTrue(target['enoughSamples'])

    def test_thresholds_are_strict_and_search_has_its_own(self):
        at_limit = ts.summarize(report(*[timing(total=12000) for _ in range(20)]))
        self.assertFalse(at_limit['groups']['FAQ']['target']['met'], 'exactly 12 s is not under 12 s')
        search = ts.summarize(report(*[timing('SEARCH_VEHICLES', total=15000, search=40) for _ in range(20)]))
        self.assertTrue(search['groups']['SEARCH']['target']['met'], '15 s search is under its 18 s p50 and 25 s p95')
        self.assertEqual('2026-11-20', search['thresholds']['approvedOn'])

    def test_a_thresholds_file_is_checked_and_can_be_given_on_the_command_line(self):
        with tempfile.TemporaryDirectory() as tmp:
            bad = Path(tmp) / 'bad.json'
            bad.write_text(json.dumps({'schemaVersion': 'other'}), encoding='utf-8')
            with self.assertRaises(ValueError):
                ts.load_thresholds(bad)
            custom = Path(tmp) / 't.json'
            custom.write_text(json.dumps({'schemaVersion': 'kdrive-latency-thresholds-v1', 'minSamples': 1,
                                          'chat': {'FAQ': {'p50Ms': 1000, 'p95Ms': 2000}}}), encoding='utf-8')
            src, out = Path(tmp) / 'r.json', Path(tmp) / 's.json'
            src.write_text(json.dumps(report(timing(total=5000))), encoding='utf-8')
            ts.main([str(src), '--out', str(out), '--thresholds', str(custom)])
            target = json.loads(out.read_text(encoding='utf-8'))['groups']['FAQ']['target']
            self.assertEqual((1000, False, True), (target['p50Ms'], target['met'], target['enoughSamples']))


if __name__ == '__main__':
    unittest.main()
