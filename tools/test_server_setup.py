import pathlib
import subprocess
import unittest

TOOLS = pathlib.Path(__file__).resolve().parent
SCRIPT = TOOLS / 'server-setup.sh'


def run(*args):
    return subprocess.run(['bash', str(SCRIPT), *args], capture_output=True, text=True)


class ServerSetupTest(unittest.TestCase):
    def test_dry_run_renders_the_domain_and_touches_nothing(self):
        result = run('--host', 'myserver', '--domain', 'hf.example.net', '--dry-run')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('ssh myserver -- sudo bash /home/dev/Projects/hellfire-ass/tools/provision-remote.sh --repo-dir /home/dev/Projects/hellfire-ass --domain hf.example.net', result.stdout)
        self.assertIn('git clone https://', result.stdout)
        self.assertNotIn('certbot', result.stdout.replace('provision-remote', ''))
        self.assertNotIn('@HELLFIRE_DOMAIN@', result.stdout)

    def test_bad_arguments_are_rejected(self):
        for args in (['--host', 'h'], ['--host', '-oProxyCommand=x', '--domain', 'a.example.net'],
                     ['--host', 'h', '--domain', 'a b;rm.example.net'], ['--host', 'h', '--domain', 'localhost'],
                     ['--host', 'h', '--domain', 'a.example.net', '--remote-repo', '/x/../y'],
                     ['--host', 'h', '--domain', 'a.example.net', '--repo-url', '-oProxyCommand=x']):
            self.assertEqual(2, run(*args, '--dry-run').returncode, args)

    def test_template_has_only_the_placeholder_and_a_removable_tls_part(self):
        text = (TOOLS.parent / 'web/nginx/hellfire.public.conf.template').read_text()
        self.assertNotIn('example.org', text)
        self.assertEqual(1, text.splitlines().count('# BEGIN DEFAULT'))
        self.assertEqual(1, text.splitlines().count('# BEGIN TLS'))
        http_only = text.split('\n# BEGIN TLS\n')[0]
        self.assertNotIn('ssl_certificate', http_only)
        self.assertIn('acme-challenge', http_only)


if __name__ == '__main__':
    unittest.main()
