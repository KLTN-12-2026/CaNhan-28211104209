"""Checks for the local full-feature launcher; nothing here starts the real backend or Docker."""
import importlib.util
import io
import os
import socket
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('local_full', Path(__file__).with_name('start-local-full.py'))
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)

GOOD = {'DB_URL': 'jdbc:mysql://127.0.0.1:33385/kdrive?useSSL=false', 'DB_USER': 'u',
        'DB_PASSWORD': 'p', 'JWT_SECRET': 'x' * 32, 'EMAIL_OTP_SECRET': 'o' * 32}


class EnvLoading(unittest.TestCase):
    def test_smtp_requires_file_credentials_and_keeps_them_backend_only(self):
        creds = {'MAIL_USERNAME': 'fixture', 'MAIL_PASSWORD': 'fixture-password'}
        env = dict(creds)
        for key in creds:
            with self.assertRaisesRegex(launcher.StartError, key):
                launcher.configure_mail('smtp', env, {k: v for k, v in creds.items() if k != key})
        launcher.configure_mail(launcher.parse_args(['--mail', 'smtp']).mail, env, creds)
        self.assertEqual('smtp', env['MAIL_MODE'])
        self.assertTrue(creds.keys().isdisjoint(launcher.frontend_env(env, 8080)))
        launcher.configure_mail(launcher.parse_args([]).mail, env, {})
        self.assertEqual('dev-log', env['MAIL_MODE'])

    def test_application_yml_still_reads_every_feature_flag(self):
        keys = launcher.allowed_keys(launcher.APPLICATION_YML.read_text(encoding='utf-8'))
        for key in list(launcher.FEATURE_DEFAULTS) + list(launcher.REQUIRED):
            self.assertIn(key, keys)

    def test_gemini_chat_key_and_limits_pass_through_the_launcher(self):
        # G1 (RT-GEM-CHAT): Gemini is the default chat model, so its key and limits must reach the backend.
        keys = launcher.allowed_keys(launcher.APPLICATION_YML.read_text(encoding='utf-8'))
        for key in ('GEMINI_API_KEY', 'AI_CHAT_PROVIDER', 'GEMINI_CHAT_MODEL', 'GEMINI_ITINERARY_MODEL', 'AI_ITINERARY_EXPLANATION', 'GEMINI_DAILY_LIMIT', 'GEMINI_PER_MINUTE_LIMIT'):
            self.assertIn(key, keys)
        expected = {'GEMINI_API_KEY': 'fake-launcher-key', 'GEMINI_ITINERARY_MODEL': 'gemini-3.5-flash-lite',
                    'AI_ITINERARY_EXPLANATION': 'template'}
        values = launcher.parse_env_file(''.join(f'{key}={value}\n' for key, value in expected.items()) + 'NOT_IN_YML=x\n', keys)
        self.assertEqual(expected, values)
        env, _ = launcher.build_env({}, values)
        self.assertEqual(expected, {key: env[key] for key in expected})

    def test_parse_keeps_allowed_keys_and_strips_quotes(self):
        text = '# c\nexport DB_USER="kdrive"\nDB_PASSWORD=\'p=1\'\nUNKNOWN=1\nbroken line\n DEPOSIT_ENABLED = false \n'
        values = launcher.parse_env_file(text, {'DB_USER', 'DB_PASSWORD', 'DEPOSIT_ENABLED'})
        self.assertEqual(values, {'DB_USER': 'kdrive', 'DB_PASSWORD': 'p=1', 'DEPOSIT_ENABLED': 'false'})

    def test_precedence_shell_over_file_over_default(self):
        shell = {'QWEN_PARSER_ENABLED': 'false', 'DB_USER': 'shell', 'SPRING_PROFILES_ACTIVE': 'x',
                 'VITE_DATA_MODE': 'demo'}
        file_values = {'DEPOSIT_METHOD': 'VNPAY_SANDBOX', 'DB_USER': 'file', 'DB_URL': 'jdbc:x'}
        env, sources = launcher.build_env(shell, file_values)
        self.assertEqual(env['QWEN_PARSER_ENABLED'], 'false')
        self.assertEqual(sources['QWEN_PARSER_ENABLED'], 'shell')
        self.assertEqual(env['DEPOSIT_METHOD'], 'VNPAY_SANDBOX')
        self.assertEqual(sources['DEPOSIT_METHOD'], 'env file')
        self.assertEqual(env['DEPOSIT_ENABLED'], 'true')
        self.assertEqual(env['AI_RECOMMENDATION_ENABLED'], 'true')
        self.assertEqual(sources['DEPOSIT_ENABLED'], 'script default')
        self.assertEqual(env['DB_USER'], 'shell')
        self.assertEqual(env['DB_URL'], 'jdbc:x')
        self.assertNotIn('SPRING_PROFILES_ACTIVE', env)
        self.assertNotIn('VITE_DATA_MODE', env)

    def test_defaults_turn_on_qr_demo_and_ai(self):
        env, sources = launcher.build_env({}, {})
        self.assertEqual(env['DEPOSIT_METHOD'], 'DEMO_QR_MANUAL')
        self.assertNotIn('QWEN_PARSER_ENABLED', env)
        self.assertNotIn('QWEN_PARSER_ENABLED', sources)
        self.assertEqual(launcher.effective_providers(env), ('gemini', 'gemini'))
        self.assertFalse(launcher.needs_ollama(env))
        self.assertEqual(env['MAIL_MODE'], 'dev-log')
        self.assertEqual(env['RENTAL_BALANCE_ENABLED'], 'true')
        self.assertEqual(env['RETURN_POLICY_ENABLED'], 'true')

    def test_trial_policies_can_be_turned_off_in_file(self):
        env, sources = launcher.build_env({}, {'RETURN_POLICY_ENABLED': 'false'})
        self.assertEqual((env['RETURN_POLICY_ENABLED'], sources['RETURN_POLICY_ENABLED']), ('false', 'env file'))
        self.assertEqual(env['RENTAL_BALANCE_ENABLED'], 'true')
        self.assertNotIn('AI_ROUTING_ENABLED', env)

    def test_mail_mode_from_file_wins(self):
        env, sources = launcher.build_env({}, {'MAIL_MODE': 'smtp'})
        self.assertEqual((env['MAIL_MODE'], sources['MAIL_MODE']), ('smtp', 'env file'))


class ProviderSelection(unittest.TestCase):
    def test_either_qwen_provider_enables_ollama(self):
        for key, expected in (('AI_CHAT_PROVIDER', ('qwen', 'gemini')),
                              ('AI_CRITERIA_PROVIDER', ('gemini', 'qwen'))):
            with self.subTest(key=key):
                env, sources = launcher.build_env({}, {key: 'qwen'})
                self.assertEqual(launcher.effective_providers(env), expected)
                self.assertEqual(env['QWEN_PARSER_ENABLED'], 'true')
                self.assertEqual(sources['QWEN_PARSER_ENABLED'], 'script default')
                self.assertTrue(launcher.needs_ollama(env))
                self.assertFalse(launcher.needs_ollama(env, no_ollama=True))

    def test_shell_disable_wins_for_qwen(self):
        env, sources = launcher.build_env({'QWEN_PARSER_ENABLED': 'false'},
                                         {'AI_CHAT_PROVIDER': 'qwen', 'QWEN_PARSER_ENABLED': 'true'})
        self.assertEqual(env['QWEN_PARSER_ENABLED'], 'false')
        self.assertEqual(sources['QWEN_PARSER_ENABLED'], 'shell')
        self.assertFalse(launcher.needs_ollama(env))

    def test_provider_shell_override_is_used_before_defaults(self):
        env, _ = launcher.build_env({'AI_CHAT_PROVIDER': 'gemini'}, {'AI_CHAT_PROVIDER': 'qwen'})
        self.assertEqual(launcher.effective_providers(env), ('gemini', 'gemini'))
        self.assertNotIn('QWEN_PARSER_ENABLED', env)
        self.assertFalse(launcher.needs_ollama(env))

    def test_explicit_qwen_flag_passes_through_without_qwen_provider(self):
        for shell, values, source in (({'QWEN_PARSER_ENABLED': 'true'}, {}, 'shell'),
                                       ({}, {'QWEN_PARSER_ENABLED': 'true'}, 'env file')):
            with self.subTest(source=source):
                env, sources = launcher.build_env(shell, values)
                self.assertEqual(env['QWEN_PARSER_ENABLED'], 'true')
                self.assertEqual(sources['QWEN_PARSER_ENABLED'], source)
                self.assertFalse(launcher.needs_ollama(env))

    def test_gemini_missing_or_blank_key_warns_without_secret(self):
        fake_key = 'fake-secret-kept-elsewhere'
        for key_values in ({}, {'GEMINI_API_KEY': ''}, {'GEMINI_API_KEY': '  '}):
            with self.subTest(key_values=key_values), patch('sys.stdout', new_callable=io.StringIO) as output:
                env, _ = launcher.build_env({'UNRELATED_SECRET': fake_key}, key_values)
                launcher.warn_missing_gemini_key(env)
                self.assertIn('WARNING', output.getvalue())
                self.assertIn('503 / form fallback', output.getvalue())
                self.assertNotIn(fake_key, output.getvalue())

    def test_merged_key_precedence_and_warning(self):
        fake_key = 'fake-gemini-secret'
        for shell, values, warning in (({}, {'GEMINI_API_KEY': fake_key}, False),
                                       ({'GEMINI_API_KEY': fake_key}, {'GEMINI_API_KEY': ''}, False),
                                       ({'GEMINI_API_KEY': ' '}, {'GEMINI_API_KEY': fake_key}, True)):
            with self.subTest(warning=warning), patch('sys.stdout', new_callable=io.StringIO) as output:
                env, _ = launcher.build_env(shell, values)
                launcher.warn_missing_gemini_key(env)
                self.assertEqual('WARNING' in output.getvalue(), warning)
                self.assertNotIn(fake_key, output.getvalue())

    def test_only_qwen_does_not_warn_about_gemini_key(self):
        with patch('sys.stdout', new_callable=io.StringIO) as output:
            launcher.warn_missing_gemini_key({'AI_CHAT_PROVIDER': 'qwen', 'AI_CRITERIA_PROVIDER': 'qwen'})
            self.assertEqual(output.getvalue(), '')

    def test_health_summary_missing_keys(self):
        expected = 'AI chat: provider=?, readiness=?; AI criteria: provider=?, readiness=?'
        for health in ({}, {'ai': {}}, {'ai': {'chat': {}, 'criteria': {}}}, {'ai': None}):
            with self.subTest(health=health):
                self.assertEqual(launcher.ai_summary(health), expected)
        self.assertEqual(launcher.ai_summary({'ai': {'chat': {'provider': 'gemini', 'readiness': 'READY'},
                                                   'criteria': {'provider': 'qwen'}}}),
                         'AI chat: provider=gemini, readiness=READY; AI criteria: provider=qwen, readiness=?')


class Guards(unittest.TestCase):
    def test_qr_image_found_in_private_folder(self):
        with tempfile.TemporaryDirectory() as folder:
            env, source = launcher.qr_image_env(dict(GOOD), folder)
            self.assertNotIn('DEPOSIT_QR_IMAGE', env)
            self.assertEqual(source, 'none (generated DEMO QR)')
            Path(folder, 'qr-coc.jpg').write_bytes(bytes([0xFF, 0xD8, 0xFF]))
            env, source = launcher.qr_image_env(dict(GOOD), folder)
            self.assertEqual(env['DEPOSIT_QR_IMAGE'], str(Path(folder, 'qr-coc.jpg')))
            self.assertEqual(source, 'script default')
            self.assertNotIn('DEPOSIT_QR_IMAGE', GOOD)

    def test_qr_image_from_shell_or_file_wins(self):
        with tempfile.TemporaryDirectory() as folder:
            Path(folder, 'qr-coc.png').write_bytes(b'x')
            env, source = launcher.qr_image_env({**GOOD, 'DEPOSIT_QR_IMAGE': 'E:/other.png'}, folder)
            self.assertEqual(env['DEPOSIT_QR_IMAGE'], 'E:/other.png')
            self.assertEqual(source, 'shell/env file')

    def test_application_yml_reads_the_qr_image_setting(self):
        self.assertIn('DEPOSIT_QR_IMAGE', launcher.allowed_keys(launcher.APPLICATION_YML.read_text(encoding='utf-8')))
        self.assertEqual(launcher.QR_IMAGE_DIR.parts[-2:], (".runtime", "private-payment-qr"))

    def test_good_env_returns_db_endpoint(self):
        self.assertEqual(launcher.check_env(dict(GOOD)), ('127.0.0.1', 33385))

    def test_missing_settings_are_named_without_values(self):
        with self.assertRaisesRegex(launcher.StartError, 'DB_PASSWORD, JWT_SECRET') as caught:
            launcher.check_env({'DB_URL': GOOD['DB_URL'], 'DB_USER': 'secret-user'})
        self.assertNotIn('secret-user', str(caught.exception))

    def test_missing_email_otp_secret_named_without_values(self):
        env = dict(GOOD); del env['EMAIL_OTP_SECRET']
        with self.assertRaisesRegex(launcher.StartError, 'EMAIL_OTP_SECRET') as caught:
            launcher.check_env(env)
        self.assertNotIn('x' * 32, str(caught.exception))

    def test_short_email_otp_secret_refused_by_bytes(self):
        with self.assertRaisesRegex(launcher.StartError, 'EMAIL_OTP_SECRET must be at least 32 bytes'):
            launcher.check_env(dict(GOOD, EMAIL_OTP_SECRET='o' * 31))
        self.assertEqual(launcher.check_env(dict(GOOD, EMAIL_OTP_SECRET='ồ' * 11)), ('127.0.0.1', 33385))

    def test_routing_off_leaves_env_untouched(self):
        self.assertNotIn('AI_ROUTING_ENABLED', launcher.routing_env(dict(GOOD), False, False))

    def test_routing_needs_running_osrm(self):
        with self.assertRaisesRegex(launcher.StartError, 'OSRM on 127.0.0.1:5000'):
            launcher.routing_env(dict(GOOD), True, False)
        self.assertEqual(launcher.routing_env(dict(GOOD), True, True)['AI_ROUTING_ENABLED'], 'true')

    def test_short_jwt_refused(self):
        with self.assertRaisesRegex(launcher.StartError, 'JWT_SECRET'):
            launcher.check_env(dict(GOOD, JWT_SECRET='short'))

    def test_port_3306_refused(self):
        for url in ('jdbc:mysql://127.0.0.1:3306/kdrive', 'jdbc:mysql://localhost/kdrive'):
            with self.assertRaisesRegex(launcher.StartError, '3306'):
                launcher.check_env(dict(GOOD, DB_URL=url))

    def test_non_mysql_url_refused(self):
        with self.assertRaisesRegex(launcher.StartError, 'jdbc:mysql'):
            launcher.check_env(dict(GOOD, DB_URL='jdbc:h2:mem:x'))

    def test_occupied_port_refused_and_owner_keeps_running(self):
        with socket.socket() as owner:
            owner.bind(('127.0.0.1', 0)); owner.listen(); port = owner.getsockname()[1]
            with self.assertRaisesRegex(launcher.StartError, f'Port {port}'):
                launcher.require_free((port,))
            with socket.create_connection(('127.0.0.1', port), timeout=1):
                pass

    def test_frontend_gets_api_mode_but_no_backend_secrets(self):
        env = dict(GOOD, SEED_PASSWORD='s', PATH='p', TOKEN_MINUTES='30')
        result = launcher.frontend_env(env, 8080, {'TOKEN_MINUTES': '30'})
        for key in ('DB_URL', 'DB_USER', 'DB_PASSWORD', 'JWT_SECRET', 'EMAIL_OTP_SECRET', 'SEED_PASSWORD', 'TOKEN_MINUTES'):
            self.assertNotIn(key, result)
        self.assertEqual(result['PATH'], 'p')
        self.assertEqual(result['VITE_DATA_MODE'], 'api')
        self.assertEqual(result['VITE_API_BASE_URL'], '/api/v1')
        self.assertEqual(result['VITE_PROXY_TARGET'], 'http://127.0.0.1:8080')

    def test_unreachable_db_stops_before_any_process(self):
        with socket.socket() as probe:
            probe.bind(('127.0.0.1', 0)); free = probe.getsockname()[1]
        with tempfile.TemporaryDirectory() as folder:
            env_file = Path(folder) / 'backend.env'
            env_file.write_text('\n'.join(f'{k}={v}' for k, v in
                                          dict(GOOD, DB_URL=f'jdbc:mysql://127.0.0.1:{free}/kdrive').items()))
            with patch.dict(os.environ, {}, clear=True), \
                    patch.object(launcher.subprocess, 'Popen') as popen, \
                    patch.object(launcher.subprocess, 'run') as run:
                with self.assertRaisesRegex(launcher.StartError, 'not reachable'):
                    launcher.main(['--env-file', str(env_file)])
                popen.assert_not_called(); run.assert_not_called()

    def test_missing_env_file_refused(self):
        with self.assertRaisesRegex(launcher.StartError, 'Env file not found'):
            launcher.main(['--env-file', 'does-not-exist.env'])


class Ollama(unittest.TestCase):
    class FakeLauncher:
        def __init__(self):
            self.calls = []

        def spawn(self, label, args, cwd, env):
            self.calls.append((label, args, env))
            return type('P', (), {'pid': 1})()

    def test_running_ollama_is_reused_not_started(self):
        fake = self.FakeLauncher()
        tags = {'models': [{'name': 'qwen3:8b'}]}
        with patch.object(launcher, 'port_open', return_value=True), \
                patch.object(launcher, 'get_json', return_value=tags):
            launcher.ensure_ollama(fake, 'qwen3:8b', 5)
        self.assertEqual(fake.calls, [])

    def test_stopped_ollama_is_started_on_loopback(self):
        fake = self.FakeLauncher()
        with tempfile.NamedTemporaryFile(suffix='.exe', delete=False) as exe:
            exe_path = Path(exe.name)
        try:
            with patch.object(launcher, 'OLLAMA_EXE', exe_path), \
                    patch.object(launcher, 'port_open', return_value=False), \
                    patch.object(launcher, 'get_json', return_value={'models': [{'name': 'qwen3:8b'}]}):
                launcher.ensure_ollama(fake, 'qwen3:8b', 5)
        finally:
            exe_path.unlink()
        self.assertEqual(len(fake.calls), 1)
        label, args, env = fake.calls[0]
        self.assertEqual((label, args[1:]), ('ollama', ['serve']))
        self.assertEqual(env['OLLAMA_HOST'], '127.0.0.1:11434')

    def test_missing_ollama_exe_refused(self):
        with patch.object(launcher, 'OLLAMA_EXE', Path('Z:/nope/ollama.exe')), \
                patch.object(launcher, 'port_open', return_value=False):
            with self.assertRaisesRegex(launcher.StartError, 'ollama.exe'):
                launcher.ensure_ollama(self.FakeLauncher(), 'qwen3:8b', 5)

    def test_model_presence(self):
        tags = {'models': [{'name': 'qwen3:8b'}, {'name': 'llama3:latest'}]}
        self.assertTrue(launcher.model_present(tags, 'qwen3:8b'))
        self.assertTrue(launcher.model_present(tags, 'llama3'))
        self.assertFalse(launcher.model_present(tags, 'qwen3:4b'))


class StopStartedOnly(unittest.TestCase):
    """Real processes: stop_all ends the started tree and leaves other processes alone."""

    @staticmethod
    def alive(pid):
        if os.name == 'nt':
            out = launcher.subprocess.run(['tasklist', '/FI', f'PID eq {pid}', '/NH'],
                                          capture_output=True, text=True).stdout
            return str(pid) in out
        try:
            os.kill(pid, 0); return True
        except OSError:
            return False

    def test_stop_all_kills_child_and_grandchild_but_not_outsider(self):
        import sys
        with tempfile.TemporaryDirectory() as folder:
            logs = Path(folder); pid_file = logs / 'grandchild.pid'
            outsider = launcher.subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])
            try:
                code = ('import subprocess,sys,time;'
                        'g=subprocess.Popen([sys.executable,"-c","import time; time.sleep(60)"]);'
                        f'open(r"{pid_file}","w").write(str(g.pid));time.sleep(60)')
                runner = launcher.Launcher(logs)
                child = runner.spawn('probe', [sys.executable, '-c', code], folder, dict(os.environ))
                deadline = time.monotonic() + 20
                while not (pid_file.exists() and pid_file.read_text()) and time.monotonic() < deadline:
                    time.sleep(.2)
                grandchild = int(pid_file.read_text())
                runner.stop_all()
                time.sleep(1)
                self.assertIsNotNone(child.poll())
                self.assertFalse(self.alive(grandchild))
                self.assertIsNone(outsider.poll())
                self.assertEqual(runner.started, [])
            finally:
                outsider.kill(); outsider.wait()


class Npm(unittest.TestCase):
    def test_windows_uses_npm_cmd_not_shell_script(self):
        found = {'npm': 'C:/node/npm', 'npm.cmd': 'C:/node/npm.cmd'}
        self.assertEqual(launcher.find_npm(found.get, windows=True), 'C:/node/npm.cmd')
        self.assertEqual(launcher.find_npm(found.get, windows=False), 'C:/node/npm')

    def test_windows_without_npm_cmd_is_not_found(self):
        self.assertIsNone(launcher.find_npm({'npm': 'C:/node/npm'}.get, windows=True))


class JarFreshness(unittest.TestCase):
    def test_stale_when_missing_or_older_than_source(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); src = root / 'src'; src.mkdir()
            source = src / 'A.java'; source.write_text('a'); jar = root / 'app.jar'
            self.assertTrue(launcher.jar_is_stale(jar, (src,)))
            jar.write_text('j')
            os.utime(source, (time.time() - 100, time.time() - 100))
            self.assertFalse(launcher.jar_is_stale(jar, (src,)))
            os.utime(source, (time.time() + 100, time.time() + 100))
            self.assertTrue(launcher.jar_is_stale(jar, (src,)))


if __name__ == '__main__':
    unittest.main()
