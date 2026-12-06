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
        cmd = rl.maven_command('gemini', 'c.json', 'o.json', 9000, 'mvnw')
        self.assertIn('-Dapp.ai-chat-provider=gemini', cmd)
        self.assertIn('-Dai.chat.paceMs=9000', cmd)
        self.assertFalse(any('ai.eval.model' in c for c in cmd))
        self.assertFalse(any('KEY' in c.upper() for c in cmd))
        self.assertEqual(cmd[-1], 'test')

    def test_the_removed_qwen_provider_is_refused(self):
        # RM-QWEN (05/12/2026): gemini is the only chat provider.
        with self.assertRaises(SystemExit):
            rl.maven_command('qwen', 'c.json', 'o.json', 0, 'mvnw')
        with self.assertRaises(SystemExit):
            rl.main(['--provider', 'gemini', '--dir', tempfile.mkdtemp(), '--key-env-file', 'x'])

    def test_branch_names_default_to_fixture_and_website_is_passed_through(self):
        self.assertIn('-Dai.chat.branchNames=fixture', rl.maven_command('gemini', 'c', 'o', 0, 'mvnw'))
        cmd = rl.maven_command('gemini', 'c', 'o', 0, 'mvnw', 'website')
        self.assertIn('-Dai.chat.branchNames=website', cmd)
        self.assertNotIn('-Dai.chat.branchNames=fixture', cmd)
        with self.assertRaises(SystemExit):
            rl.maven_command('gemini', 'c', 'o', 0, 'mvnw', 'Website')

    def test_bad_provider_or_pace_refused(self):
        with self.assertRaises(SystemExit):
            rl.maven_command('openai', 'c', 'o', 0, 'mvnw')
        with self.assertRaises(SystemExit):
            rl.maven_command('gemini', 'c', 'o', 60001, 'mvnw')

    def test_main_refuses_paths_outside_runtime_and_gemini_without_key(self):
        with self.assertRaises(SystemExit):
            rl.main(['--provider', 'gemini', '--dir', tempfile.mkdtemp(), '--key-env-file', 'x'])


if __name__ == '__main__':
    unittest.main()
