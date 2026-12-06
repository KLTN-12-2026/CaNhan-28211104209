"""Start the local KDrive website with QR DEMO deposit and AI turned on.

One command for daily self-testing on this machine:
  python scripts/operations/start-local-full.py

What it does:
- reads backend/.env.local (only keys used by application.yml); shell variables win over
  the file, the file wins over this script's feature defaults;
- turns on DEPOSIT_ENABLED / DEPOSIT_METHOD=DEMO_QR_MANUAL /
  AI_RECOMMENDATION_ENABLED, RENTAL_BALANCE_ENABLED / RETURN_POLICY_ENABLED and MAIL_MODE=dev-log
  unless the shell or the file says otherwise (new bookings only; old bookings keep their stored policy);
- requires EMAIL_OTP_SECRET (at least 32 bytes) since email verification (EV1);
- with --routing, turns on AI_ROUTING_ENABLED and requires OSRM already answering on
  127.0.0.1:5000 (it never starts the OSRM container);
- defaults chat and criteria providers to Gemini; warns without exposing secrets when
  GEMINI_API_KEY is missing or blank (assistant 503 / form fallback);
- defaults QWEN_PARSER_ENABLED to true only when either effective provider is Qwen;
  checks/reuses/starts Ollama only for enabled Qwen and without --no-ollama;
- rebuilds the backend JAR only when it is missing or older than backend sources;
- starts the JAR (JDK 21) and Vite in API mode, waits for health, and on Ctrl+C stops only
  the processes it started; reports chat/criteria providers and readiness from health.
It never starts, stops or resets Docker/MySQL, never changes application.yml and never
prints secret values. Logs go to .runtime/local-full/<timestamp>/.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import time
import urllib.request

REPO = Path(__file__).resolve().parents[2]
BACKEND = REPO / 'backend'
FRONTEND = REPO / 'frontend'
JAR = BACKEND / 'target/kdrive-0.1.0-SNAPSHOT.jar'
APPLICATION_YML = BACKEND / 'src/main/resources/application.yml'
JAVA_HOME = Path(os.environ.get('KDRIVE_JAVA_HOME', 'E:/Tools/Java/jdk-21.0.12.1+1'))
OLLAMA_EXE = Path(os.environ.get('KDRIVE_OLLAMA_EXE',
                                 'C:/Users/LENOVO/AppData/Local/Programs/Ollama/ollama.exe'))
OLLAMA_MODELS = os.environ.get('KDRIVE_OLLAMA_MODELS', 'E:/AI_Cache/ollama')
OLLAMA_PORT = 11434
REQUIRED = ('DB_URL', 'DB_USER', 'DB_PASSWORD', 'JWT_SECRET', 'EMAIL_OTP_SECRET')
OSRM_PORT = 5000
# TS1-QRIMG: an owner's bank QR picture for illustration on the DEMO deposit page, kept outside Git.
QR_IMAGE_DIR = REPO / '.runtime' / 'private-payment-qr'
QR_IMAGE_NAMES = ('qr-coc.png', 'qr-coc.jpg', 'qr-coc.jpeg')
FEATURE_DEFAULTS = {
    'DEPOSIT_ENABLED': 'true',
    'DEPOSIT_METHOD': 'DEMO_QR_MANUAL',
    'QWEN_PARSER_ENABLED': 'true',
    'AI_RECOMMENDATION_ENABLED': 'true',
    'MAIL_MODE': 'dev-log',
    'RENTAL_BALANCE_ENABLED': 'true',
    'RETURN_POLICY_ENABLED': 'true',
}
# Variables that would silently redirect Spring or Vite away from this launcher's settings.
DROPPED_PREFIXES = ('SPRING_', 'VITE_')
CREATE_NO_WINDOW = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
NEW_GROUP = getattr(subprocess, 'CREATE_NEW_PROCESS_GROUP', 0)


class StartError(RuntimeError):
    """A refusal before or during start; the message never contains secret values."""


def allowed_keys(yml_text):
    return set(re.findall(r'\$\{([A-Z_][A-Z0-9_]*)', yml_text))


def parse_env_file(text, allowed):
    values = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith('#'):
            continue
        if line.startswith('export '):
            line = line[len('export '):].strip()
        key, sep, value = line.partition('=')
        key, value = key.strip(), value.strip()
        if not sep or not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*', key) or key not in allowed:
            continue
        if len(value) >= 2 and value[0] == value[-1] and value[0] in '"\'':
            value = value[1:-1]
        values[key] = value
    return values


def build_env(shell_env, file_values, feature_defaults=FEATURE_DEFAULTS):
    """Precedence: shell > env file > feature defaults. Returns (env, feature sources)."""
    env = {k: v for k, v in shell_env.items() if not k.startswith(DROPPED_PREFIXES)}
    for key, value in file_values.items():
        env.setdefault(key, value)
    sources = {}
    for key, value in feature_defaults.items():
        if key in shell_env:
            sources[key] = 'shell'
        elif key in file_values:
            sources[key] = 'env file'
        elif key == 'QWEN_PARSER_ENABLED' and 'qwen' not in effective_providers(env):
            continue
        else:
            env[key] = value
            sources[key] = 'script default'
    return env, sources


def effective_providers(env):
    """Chat and criteria providers after merging; unset providers default to Gemini."""
    return tuple(env.get(key, 'gemini').strip().lower()
                 for key in ('AI_CHAT_PROVIDER', 'AI_CRITERIA_PROVIDER'))


def needs_ollama(env, no_ollama=False):
    return ('qwen' in effective_providers(env)
            and env.get('QWEN_PARSER_ENABLED', '').lower() == 'true'
            and not no_ollama)


def warn_missing_gemini_key(env):
    if 'gemini' in effective_providers(env) and not env.get('GEMINI_API_KEY', '').strip():
        print('WARNING: GEMINI_API_KEY is missing or blank; the assistant will answer '
              '503 / form fallback.')


def ai_summary(health):
    ai = health.get('ai') or {}
    parts = []
    for name in ('chat', 'criteria'):
        details = ai.get(name) or {}
        parts.append(f'AI {name}: provider={details.get("provider", "?")}, '
                     f'readiness={details.get("readiness", "?")}')
    return '; '.join(parts)


def configure_mail(mode, env, file_values):
    if mode == 'smtp':
        for key in ('MAIL_USERNAME', 'MAIL_PASSWORD'):
            if not file_values.get(key, '').strip() or not env.get(key, '').strip():
                raise StartError(f'Missing SMTP setting: {key}')
    env['MAIL_MODE'] = mode


def qr_image_env(env, folder=QR_IMAGE_DIR):
    """DEPOSIT_QR_IMAGE from the shell or env file wins; otherwise the first picture found in the private folder."""
    if env.get('DEPOSIT_QR_IMAGE'):
        return env, 'shell/env file'
    for name in QR_IMAGE_NAMES:
        picture = Path(folder) / name
        if picture.is_file():
            return {**env, 'DEPOSIT_QR_IMAGE': str(picture)}, 'script default'
    return env, 'none (generated DEMO QR)'


def db_endpoint(db_url):
    match = re.match(r'jdbc:mysql://([^/:?]+)(?::(\d+))?/', db_url or '')
    if not match:
        raise StartError('DB_URL must look like jdbc:mysql://host:port/schema')
    return match.group(1), int(match.group(2) or 3306)


def check_env(env):
    missing = [key for key in REQUIRED if not env.get(key)]
    if missing:
        raise StartError('Missing backend setting(s): ' + ', '.join(missing)
                         + ' (set them in backend/.env.local or the shell)')
    if len(env['JWT_SECRET']) < 32:
        raise StartError('JWT_SECRET must be at least 32 characters')
    if len(env['EMAIL_OTP_SECRET'].encode('utf-8')) < 32:
        raise StartError('EMAIL_OTP_SECRET must be at least 32 bytes')
    host, port = db_endpoint(env['DB_URL'])
    if port == 3306:
        raise StartError('DB_URL points to port 3306, which belongs to another project; '
                         'use the KDrive MySQL port')
    return host, port


def routing_env(env, enabled, osrm_open):
    """--routing: the itinerary/route preview needs OSRM on 127.0.0.1:5000, started by the user beforehand."""
    if not enabled:
        return env
    if not osrm_open:
        raise StartError(f'--routing needs OSRM on 127.0.0.1:{OSRM_PORT}; start the registered OSRM '
                         'container first (this script does not start Docker)')
    return dict(env, AI_ROUTING_ENABLED='true')


def port_open(port, host='127.0.0.1', timeout=.5):
    with socket.socket() as sock:
        sock.settimeout(timeout)
        return sock.connect_ex((host, port)) == 0


def require_free(ports):
    for port in ports:
        if port_open(port):
            raise StartError(f'Port {port} is already in use; nothing was stopped. '
                             'Close the running instance or pass another port.')


def get_json(url, timeout=5):
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return json.loads(response.read().decode('utf-8'))


def wait_for(url, predicate, timeout, label, alive=lambda: True):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if not alive():
            raise StartError(f'{label} exited during startup; read its log')
        try:
            if predicate(get_json(url)):
                return
        except (OSError, ValueError):
            pass
        time.sleep(1)
    raise StartError(f'{label} was not ready after {timeout}s; read its log')


def model_present(tags, model):
    names = {item.get('name') for item in tags.get('models', [])}
    return model in names or (':' not in model and f'{model}:latest' in names)


def frontend_env(env, backend_port, file_keys=()):
    """Vite gets API mode and the proxy target, but none of the backend's secrets."""
    secret = set(REQUIRED) | {'SEED_PASSWORD', 'VNPAY_HASH_SECRET', 'GEMINI_API_KEY', 'MAIL_USERNAME', 'MAIL_PASSWORD'} | set(file_keys)
    result = {k: v for k, v in env.items() if k not in secret}
    result.update(VITE_DATA_MODE='api', VITE_API_BASE_URL='/api/v1',
                  VITE_PROXY_TARGET=f'http://127.0.0.1:{backend_port}')
    return result


def jar_is_stale(jar=JAR, roots=(BACKEND / 'src/main', BACKEND / 'pom.xml')):
    if not jar.exists():
        return True
    built = jar.stat().st_mtime
    for root in roots:
        files = [root] if root.is_file() else root.rglob('*')
        if any(path.is_file() and path.stat().st_mtime > built for path in files):
            return True
    return False


class Launcher:
    def __init__(self, logs):
        self.logs = logs
        self.started = []  # (label, Popen) started by this run only
        self.log_files = []

    def spawn(self, label, args, cwd, env):
        log = open(self.logs / f'{label}.log', 'ab')
        process = subprocess.Popen(args, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT,
                                   stdin=subprocess.DEVNULL,
                                   creationflags=CREATE_NO_WINDOW | NEW_GROUP)
        self.started.append((label, process))
        self.log_files.append(log)
        return process

    def stop_all(self):
        for label, process in reversed(self.started):
            if process.poll() is not None:
                continue
            if os.name == 'nt':
                subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'],
                               capture_output=True, creationflags=CREATE_NO_WINDOW)
            else:
                process.send_signal(signal.SIGTERM)
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
            print(f'Stopped {label} (PID {process.pid}).')
        self.started.clear()
        for log in self.log_files:
            log.close()
        self.log_files.clear()


def ensure_ollama(launcher, model, wait_seconds):
    url = f'http://127.0.0.1:{OLLAMA_PORT}/api/tags'
    if port_open(OLLAMA_PORT):
        print('Ollama is already running on 11434; reusing it (it will not be stopped).')
    else:
        if not OLLAMA_EXE.exists():
            raise StartError('Ollama is not running and ollama.exe was not found; install it or '
                             'set KDRIVE_OLLAMA_EXE, or pass --no-ollama')
        env = dict(os.environ, OLLAMA_HOST=f'127.0.0.1:{OLLAMA_PORT}', OLLAMA_MODELS=OLLAMA_MODELS,
                   OLLAMA_NO_CLOUD='true', OLLAMA_NOPRUNE='true', OLLAMA_MAX_LOADED_MODELS='1')
        process = launcher.spawn('ollama', [str(OLLAMA_EXE), 'serve'], REPO, env)
        print(f'Started Ollama (PID {process.pid}).')
    wait_for(url, lambda tags: 'models' in tags, wait_seconds, 'Ollama')
    if not model_present(get_json(url), model):
        print(f'WARNING: model {model} is not installed in Ollama; chat will answer 503 until '
              f'`ollama pull {model}` is done.')
    else:
        print(f'Ollama has model {model}. The first question may be slow while it loads.')


def build_backend(env):
    mvnw = BACKEND / ('mvnw.cmd' if os.name == 'nt' else 'mvnw')
    print('Backend JAR is missing or older than sources; building (tests skipped) ...')
    result = subprocess.run([str(mvnw), '-q', 'package', '-DskipTests'], cwd=BACKEND,
                            env=dict(env, JAVA_HOME=str(JAVA_HOME)))
    if result.returncode != 0 or not JAR.exists():
        raise StartError('Backend build failed; fix it with ./mvnw verify before starting')


def find_npm(which=shutil.which, windows=os.name == 'nt'):
    """On Windows the extensionless `npm` is a shell script CreateProcess cannot run."""
    return which('npm.cmd') if windows else which('npm')


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--mail', choices=('smtp', 'dev-log'), default='dev-log')
    parser.add_argument('--env-file', default=str(BACKEND / '.env.local'))
    parser.add_argument('--backend-port', type=int, default=8080)
    parser.add_argument('--frontend-port', type=int, default=5173)
    parser.add_argument('--no-ollama', action='store_true', help='do not check or start Ollama')
    parser.add_argument('--skip-build', action='store_true', help='use the existing JAR as is')
    parser.add_argument('--rebuild', action='store_true', help='always rebuild the JAR')
    parser.add_argument('--routing', action='store_true',
                        help='turn on AI_ROUTING_ENABLED; OSRM must already answer on 127.0.0.1:5000')
    parser.add_argument('--timeout', type=int, default=240, help='seconds to wait per service')
    return parser.parse_args(argv)


def main(argv=None):
    args = parse_args(argv)
    env_file = Path(args.env_file)
    if not env_file.is_absolute():
        env_file = REPO / env_file
    if not env_file.exists():
        raise StartError(f'Env file not found: {env_file}')
    file_values = parse_env_file(env_file.read_text(encoding='utf-8-sig'),
                                 allowed_keys(APPLICATION_YML.read_text(encoding='utf-8')))
    env, sources = build_env(dict(os.environ), file_values)
    configure_mail(args.mail, env, file_values)
    sources['MAIL_MODE'] = '--mail'
    env['PORT'] = str(args.backend_port)
    env.setdefault('FRONTEND_ORIGIN', f'http://127.0.0.1:{args.frontend_port}')
    db_host, db_port = check_env(env)
    if not port_open(db_port, db_host):
        raise StartError(f'MySQL at {db_host}:{db_port} is not reachable; start the KDrive '
                         'MySQL container first (this script does not start Docker)')
    require_free((args.backend_port, args.frontend_port))
    env = routing_env(env, args.routing, args.routing and port_open(OSRM_PORT))
    env, qr_source = qr_image_env(env)
    java = JAVA_HOME / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    if not java.exists():
        raise StartError(f'JDK 21 not found at {JAVA_HOME}; set KDRIVE_JAVA_HOME')
    npm = find_npm()
    if not npm:
        raise StartError('npm was not found on PATH')

    print('Feature flags for this run:')
    for key in FEATURE_DEFAULTS:
        if key in sources:
            print(f'  {key}={env[key]}  ({sources[key]})')
    print(f"  AI_ROUTING_ENABLED={env.get('AI_ROUTING_ENABLED', 'false')}  ({'--routing' if args.routing else 'default'})")
    print(f"  DEPOSIT_QR_IMAGE={'set' if env.get('DEPOSIT_QR_IMAGE') else 'not set'}  ({qr_source})")
    warn_missing_gemini_key(env)

    if args.rebuild or (not args.skip_build and jar_is_stale()):
        build_backend(env)
    elif not JAR.exists():
        raise StartError('Backend JAR not found; run without --skip-build')

    logs = REPO / '.runtime/local-full' / time.strftime('%Y%m%d-%H%M%S')
    logs.mkdir(parents=True, exist_ok=True)
    launcher = Launcher(logs)
    interrupted = False
    try:
        if needs_ollama(env, args.no_ollama):
            ensure_ollama(launcher, env.get('QWEN_MODEL') or 'qwen3:4b', args.timeout)
        else:
            chat, criteria = effective_providers(env)
            print(f'Ollama is not needed (chat={chat}, criteria={criteria}).')
        backend = launcher.spawn('backend', [str(java), '-jar', str(JAR), '--server.address=127.0.0.1'],
                                 BACKEND, dict(env, JAVA_HOME=str(JAVA_HOME)))
        print(f'Starting backend (PID {backend.pid}) on 127.0.0.1:{args.backend_port} ...')
        health_url = f'http://127.0.0.1:{args.backend_port}/api/v1/health'
        wait_for(health_url, lambda body: body.get('status') == 'UP', args.timeout, 'Backend',
                 lambda: backend.poll() is None)
        print(f'Backend UP; {ai_summary(get_json(health_url))}.')

        vite_env = frontend_env(env, args.backend_port, file_values)
        frontend = launcher.spawn('frontend', [npm, 'run', 'dev', '--', '--host', '127.0.0.1',
                                               '--port', str(args.frontend_port), '--strictPort'],
                                  FRONTEND, vite_env)
        wait_for(f'http://127.0.0.1:{args.frontend_port}/api/v1/health',
                 lambda body: body.get('status') == 'UP', args.timeout, 'Frontend',
                 lambda: frontend.poll() is None)
        print(f'\nKDrive is ready: http://127.0.0.1:{args.frontend_port}')
        print(f'Logs: {logs}')
        print('Press Ctrl+C to stop the backend and frontend started here.')
        while all(process.poll() is None for label, process in launcher.started):
            time.sleep(1)
        print('A started process exited; read its log in the folder above.')
        return 1
    except KeyboardInterrupt:
        interrupted = True
        return 0
    finally:
        if interrupted:
            print('\nStopping ...')
        launcher.stop_all()


if __name__ == '__main__':
    try:
        sys.exit(main())
    except StartError as error:
        print(f'Cannot start: {error}', file=sys.stderr)
        sys.exit(2)
