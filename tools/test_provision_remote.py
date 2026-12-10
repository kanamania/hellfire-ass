import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SCRIPT = ROOT / 'tools' / 'provision-remote.sh'
STEPS = ['packages', 'node', 'postgres', 'deps', 'units', 'nginx', 'cert', 'health']
STEP_LINE = re.compile(r'^HF-STEP (\w+) (ok|skip|fail) (\S.*)$')


def run(*args):
    return subprocess.run(['bash', str(SCRIPT), *args], capture_output=True, text=True)


def step_lines(output):
    return [STEP_LINE.match(line) for line in output.splitlines() if line.startswith('HF-STEP')]


class ArgumentsTest(unittest.TestCase):
    base = ['--repo-dir', '/srv/hf', '--domain', 'hf.example.net', '--dry-run']

    def test_dry_run_prints_one_skip_line_per_step_in_order(self):
        result = run(*self.base)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = step_lines(result.stdout)
        self.assertEqual(STEPS, [m.group(1) for m in lines])
        self.assertTrue(all(m.group(2) == 'skip' for m in lines))
        self.assertTrue(all(m.group(3) == 'dry run' for m in lines))
        self.assertIn('certbot certonly --webroot -w /var/www/certbot -d hf.example.net', result.stdout)

    def test_only_limits_the_steps(self):
        lines = step_lines(run(*self.base, '--only', 'node,health').stdout)
        self.assertEqual(STEPS, [m.group(1) for m in lines])
        self.assertEqual(['dry run' if m.group(1) in ('node', 'health') else 'not selected' for m in lines], [m.group(3) for m in lines])

    def test_bad_arguments_are_rejected(self):
        bad = [
            ['--domain', 'hf.example.net'],
            ['--repo-dir', '/srv/hf'],
            ['--repo-dir', 'relative/path', '--domain', 'hf.example.net'],
            ['--repo-dir', '/srv/hf;rm -rf /', '--domain', 'hf.example.net'],
            ['--repo-dir', '/srv/../etc', '--domain', 'hf.example.net'],
            ['--repo-dir', '/srv/hf', '--domain', 'localhost'],
            ['--repo-dir', '/srv/hf', '--domain', 'a b;x.example.net'],
            ['--repo-dir', '/srv/hf', '--domain', 'HF.Example.net'],
            ['--repo-dir', '/srv/hf', '--domain', '$(id).example.net'],
            ['--repo-dir', '/srv/hf', '--domain', 'a.example.net', '--email', 'a@b.c;x'],
            ['--repo-dir', '/srv/hf', '--domain', 'a.example.net', '--run-as', 'bob;id'],
            ['--repo-dir', '/srv/hf', '--domain', 'a.example.net', '--only', 'nginx,bogus'],
            ['--repo-dir', '/srv/hf', '--domain', 'a.example.net', '--surprise'],
        ]
        for args in bad:
            result = run(*args, '--dry-run')
            self.assertEqual(2, result.returncode, args)
            self.assertEqual([], step_lines(result.stdout), args)

    def test_non_root_real_run_is_refused_before_any_step(self):
        result = run('--repo-dir', '/srv/hf', '--domain', 'hf.example.net')
        self.assertNotEqual(0, result.returncode)
        self.assertEqual([], step_lines(result.stdout))


class RenderingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        self.repo = self.tmp / 'srv' / 'hf'
        for sub in ('web/systemd', 'server/systemd', 'web/nginx'):
            shutil.copytree(ROOT / sub, self.repo / sub)
        self.out = self.tmp / 'out'

    def render(self, node_bin):
        result = run('--repo-dir', str(self.repo), '--domain', 'hf.example.net', '--run-as', 'nobody',
                     '--render-to', str(self.out), '--node-bin', node_bin)
        self.assertEqual(0, result.returncode, result.stderr)

    def test_units_use_the_real_repo_user_and_node(self):
        self.render('/opt/hellfire/node/current/bin/node')
        units = sorted(self.out.glob('*.service'))
        self.assertEqual(6, len(units))
        for unit in units:
            text = unit.read_text()
            self.assertNotIn('/home/dev', text, unit.name)
            self.assertNotIn('.nvm', text, unit.name)
            self.assertIsNone(re.search(r'@[A-Z_]+@', text), unit.name)
            self.assertIn('User=nobody', text)
            self.assertIn(str(self.repo), text)
        api = (self.out / 'hellfire-web-api.service').read_text()
        self.assertIn(f'ExecStart=/opt/hellfire/node/current/bin/node dist/src/main.js', api)
        self.assertIn(f'BindReadOnlyPaths={self.repo}/web/api', api)  # node outside /home needs no bind
        self.assertIn('ExecStart=/opt/hellfire/node/current/bin/node src/main.js', (self.out / 'hellfire-telegram.service').read_text())

    def test_node_under_home_is_bound_into_the_tmpfs_home(self):
        self.render('/home/alice/.nvm/versions/node/v24.1.0/bin/node')
        api = (self.out / 'hellfire-web-api.service').read_text()
        self.assertIn(f'BindReadOnlyPaths=/home/alice/.nvm/versions/node/v24.1.0 {self.repo}/web/api', api)

    def test_site_rendering_has_no_leftovers_and_variants(self):
        self.render('/usr/bin/node')
        http = (self.out / 'site-http.conf').read_text()
        tls = (self.out / 'site-tls.conf').read_text()
        nodefault = (self.out / 'site-tls-nodefault.conf').read_text()
        for text in (http, tls, nodefault):
            self.assertNotIn('@HELLFIRE', text)
            self.assertIn('server_name hf.example.net;', text)
        self.assertNotIn('ssl_certificate ', http)
        self.assertIn('acme-challenge', http)
        self.assertIn('/etc/letsencrypt/live/hf.example.net/fullchain.pem', tls)
        self.assertRegex(http, r'listen 80 default_server')
        self.assertRegex(tls, r'listen 443 ssl default_server')
        self.assertNotRegex(nodefault, r'listen[^\n]*default_server')


class EnvKeysTest(unittest.TestCase):
    def keys(self):
        out = run('--print-env-keys')
        self.assertEqual(0, out.returncode, out.stderr)
        rows = [line.split(' ', 3) for line in out.stdout.splitlines()]
        for row in rows:
            self.assertEqual(4, len(row), row)
            self.assertIn(row[2], ('required', 'optional'))
            self.assertTrue(row[3].strip())
        return rows

    def test_format_and_files(self):
        files = {row[0] for row in self.keys()}
        self.assertEqual({'web/.env', 'server/.env', 'server/.env.relay-whatsapp', 'server/.env.relay-telegram',
                          'server/.env.worker-whatsapp', 'server/.env.worker-telegram'}, files)

    def test_every_key_the_code_reads_is_listed(self):
        listed = {row[1] for row in self.keys()}
        read = set()
        for path in (ROOT / 'server' / 'app').glob('*.py'):
            read |= set(re.findall(r'getenv\("([A-Z0-9_]+)"', path.read_text()))
        read |= set(re.findall(r"required\('([A-Z0-9_]+)'", (ROOT / 'web/api/src/config.ts').read_text()))
        read |= set(re.findall(r'env\.([A-Z][A-Z0-9_]+)', (ROOT / 'web/api/src/config.ts').read_text()))
        for sub in ('server/whatsapp-web/src', 'server/telegram/src'):
            for path in (ROOT / sub).glob('*.js'):
                read |= set(re.findall(r'process\.env\.([A-Z0-9_]+)', path.read_text()))
        # Set by the unit files themselves, or not loaded from an env file (the website reads API_URL from its process env).
        unit_set = set()
        for path in list((ROOT / 'server/systemd').glob('*.service')) + list((ROOT / 'web/systemd').glob('*.service')):
            unit_set |= set(re.findall(r'^#?\s*Environment=([A-Z0-9_]+)=', path.read_text(), re.M))
        ignored = unit_set - {'CHROME_BIN'} | {'NODE_ENV', 'API_URL'}
        self.assertEqual(set(), (read - ignored) - listed, 'keys read by the code but missing from --print-env-keys')
        self.assertEqual(set(), listed - read, 'keys listed but never read by the code')


if __name__ == '__main__':
    unittest.main()
