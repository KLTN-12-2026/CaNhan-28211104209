import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run_chat_live as rl


class GeminiKeyTest(unittest.TestCase):
    def write(self, text):
        d = tempfile.mkdtemp()
        p = Path(d) / '.env.local'
        p.write_text(text, encoding='utf-8')
        return p

    def test_reads_only_the_gemini_key(self):
        p = self.write('DB_PASSWORD=other\nGEMINI_API_KEY="abc123"\nGEMINI_MODEL=x\n')
        self.assertEqual(rl.gemini_key(p), 'abc123')

    def test_export_form(self):
        self.assertEqual(rl.gemini_key(self.write("export GEMINI_API_KEY='k'\n")), 'k')

    def test_missing_empty_or_twice_is_refused_without_echo(self):
        for text in ['DB_PASSWORD=secret\n', 'GEMINI_API_KEY=\n', 'GEMINI_API_KEY=a\nGEMINI_API_KEY=b\n']:
            with self.assertRaises(SystemExit) as e:
                rl.gemini_key(self.write(text))
            self.assertNotIn('secret', str(e.exception))
            self.assertNotIn('=a', str(e.exception))


class MavenCommandTest(unittest.TestCase):
    def test_gemini_sets_provider_and_pace_without_key(self):
        cmd = rl.maven_command('gemini', 'c.json', 'o.json', 9000, 'mvnw', max_requests=5)
        self.assertIn('-Dapp.ai-chat-provider=gemini', cmd)
        self.assertIn('-Dai.chat.paceMs=9000', cmd)
        self.assertFalse(any('ai.eval.model' in c for c in cmd))
        self.assertFalse(any('KEY' in c.upper() for c in cmd))
        self.assertEqual(cmd[-1], 'test')

    def test_the_removed_qwen_provider_is_refused(self):
        # RM-QWEN (05/12/2026): gemini is the only chat provider.
        with self.assertRaises(SystemExit):
            rl.maven_command('qwen', 'c.json', 'o.json', 0, 'mvnw', max_requests=5)
        with self.assertRaises(SystemExit):
            rl.main(['--provider', 'gemini', '--dir', tempfile.mkdtemp(), '--key-env-file', 'x',
                     '--max-gemini-requests', '5', '--budget-purpose', 'T'])

    def test_branch_names_default_to_fixture_and_website_is_passed_through(self):
        self.assertIn('-Dai.chat.branchNames=fixture', rl.maven_command('gemini', 'c', 'o', 0, 'mvnw', max_requests=5))
        cmd = rl.maven_command('gemini', 'c', 'o', 0, 'mvnw', 'website', 5)
        self.assertIn('-Dai.chat.branchNames=website', cmd)
        self.assertNotIn('-Dai.chat.branchNames=fixture', cmd)
        with self.assertRaises(SystemExit):
            rl.maven_command('gemini', 'c', 'o', 0, 'mvnw', 'Website', 5)

    def test_bad_provider_or_pace_refused(self):
        with self.assertRaises(SystemExit):
            rl.maven_command('openai', 'c', 'o', 0, 'mvnw', max_requests=5)
        with self.assertRaises(SystemExit):
            rl.maven_command('gemini', 'c', 'o', 60001, 'mvnw', max_requests=5)

    def test_main_refuses_paths_outside_runtime_and_gemini_without_key(self):
        with self.assertRaises(SystemExit):
            rl.main(['--provider', 'gemini', '--dir', tempfile.mkdtemp(), '--key-env-file', 'x',
                     '--max-gemini-requests', '5', '--budget-purpose', 'T'])


class BudgetTest(unittest.TestCase):
    """AICI: a live run needs a cap, reserves it in the ledger first and passes it to the backend."""

    def setUp(self):
        self.prepared = Path(tempfile.mkdtemp(dir=rl.REPO / '.runtime', prefix='test-run-chat-live-'))
        (self.prepared / 'cases.json').write_text('[]', encoding='utf-8')
        tmp = Path(tempfile.mkdtemp())
        self.ledger = tmp / 'ledger.json'
        self.env_file = tmp / '.env.local'
        self.env_file.write_text('GEMINI_API_KEY=k-test\n', encoding='utf-8')
        self.calls = []
        self.midnight = rl.ai_state.minutes_to_pacific_midnight
        rl.ai_state.minutes_to_pacific_midnight = lambda now=None: 600.0
        self.original = rl.run_bounded
        rl.run_bounded = lambda cmd, cwd, env, log, timeout_s: self.calls.append((cmd, env, timeout_s)) or 0

    def tearDown(self):
        rl.run_bounded = self.original
        rl.ai_state.minutes_to_pacific_midnight = self.midnight
        import shutil
        shutil.rmtree(self.prepared, ignore_errors=True)

    def args(self, *extra):
        return ['--provider', 'gemini', '--dir', str(self.prepared), '--key-env-file', str(self.env_file),
                '--budget-purpose', 'AICI-TEST', '--ledger', str(self.ledger), *extra]

    def test_cap_is_passed_to_the_backend_and_reserved(self):
        self.assertEqual(rl.main(self.args('--max-gemini-requests', '7', '--timeout-min', '3')), 0)
        cmd, env, timeout_s = self.calls[0]
        self.assertIn('-Dapp.gemini-daily-limit=7', cmd)
        self.assertFalse(any('k-test' in c for c in cmd))
        self.assertEqual(env['GEMINI_API_KEY'], 'k-test')
        self.assertEqual(timeout_s, 180)
        data = json.loads(self.ledger.read_text(encoding='utf-8'))
        self.assertEqual([(r['requests'], r['purpose']) for r in data['reservations']], [(7, 'AICI-TEST')])

    def test_no_cap_zero_cap_or_over_the_day_cap_never_starts_maven(self):
        for extra in ([], ['--max-gemini-requests', '0'], ['--max-gemini-requests', '-2']):
            with self.assertRaises(SystemExit):
                rl.main(self.args(*extra))
        with self.assertRaises(SystemExit) as e:
            rl.main(self.args('--max-gemini-requests', '9', '--day-cap', '8'))
        self.assertIn('BUDGET_STOP', str(e.exception))
        self.assertEqual(self.calls, [])
        self.assertFalse(self.ledger.exists())

    def test_reservations_add_up_across_runs(self):
        rl.main(self.args('--max-gemini-requests', '5', '--day-cap', '8'))
        with self.assertRaises(SystemExit):
            rl.main(self.args('--max-gemini-requests', '4', '--day-cap', '8'))
        self.assertEqual(len(self.calls), 1)

    def test_a_run_that_could_cross_pacific_midnight_never_starts(self):
        original = rl.ai_state.minutes_to_pacific_midnight
        rl.ai_state.minutes_to_pacific_midnight = lambda now=None: 20.0
        try:
            with self.assertRaises(SystemExit) as e:
                rl.main(self.args('--max-gemini-requests', '5', '--timeout-min', '30'))
            self.assertIn('midnight', str(e.exception))
            self.assertEqual(self.calls, [])
            self.assertFalse(self.ledger.exists())
            self.assertEqual(rl.main(self.args('--max-gemini-requests', '5', '--timeout-min', '15')), 0)
        finally:
            rl.ai_state.minutes_to_pacific_midnight = original

    def test_maven_command_refuses_a_missing_or_bad_cap(self):
        for bad in (None, 0, -1, True, '5'):
            with self.assertRaises(SystemExit):
                rl.maven_command('gemini', 'c', 'o', 0, 'mvnw', max_requests=bad)


class TimeoutTest(unittest.TestCase):
    def test_a_run_past_its_timeout_is_stopped(self):
        import subprocess
        import time
        d = Path(tempfile.mkdtemp())
        with (d / 'log').open('wb') as log:
            start = time.monotonic()
            code = rl.run_bounded([sys.executable, '-c', 'import time; time.sleep(60)'], d, None, log, 1)
        self.assertIsNone(code)
        self.assertLess(time.monotonic() - start, 30)


if __name__ == '__main__':
    unittest.main()
