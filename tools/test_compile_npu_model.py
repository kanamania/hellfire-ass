import pathlib
import subprocess
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / 'tools' / 'compile-npu-model.sh'


def run(*args):
    return subprocess.run(['bash', str(SCRIPT), *args], capture_output=True, text=True)


class CompileNpuModelTest(unittest.TestCase):
    def test_dry_run_defaults_to_sm8750_and_names_the_output_after_it(self):
        result = run('--dry-run', '--work-dir', '/nonexistent/hf-npu')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('gemma-4-E2B-it_qualcomm_sm8750.litertlm', result.stdout)
        self.assertIn('b4f86de05f54bda24e8633ef20375b81b3fcc5dace7c6ac9f4269644267ca4aa', result.stdout)
        self.assertIn('ai-edge-litert==2.3.0', result.stdout)
        self.assertIn('MemoryMax=3500M', result.stdout)
        self.assertEqual(5, sum(line.startswith('STEP ') for line in result.stdout.splitlines()))
        self.assertFalse(pathlib.Path('/nonexistent/hf-npu').exists())

    def test_soc_is_normalised_and_used(self):
        result = run('--dry-run', '--soc', 'sm8850', '--work-dir', '/nonexistent/hf-npu')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('compile for SM8850', result.stdout)
        self.assertIn('gemma-4-E2B-it_qualcomm_sm8850.litertlm', result.stdout)

    def test_bad_arguments_are_rejected(self):
        for args in (['--soc', 'Tensor G5'], ['--soc', 'SM88'], ['--soc'], ['--memory-max', 'lots'], ['--swap-max', 'lots'], ['--work-dir', ''], ['--bogus']):
            result = run('--dry-run', *args)
            self.assertEqual(2, result.returncode, args)
            self.assertIn('compile-npu-model:', result.stderr)


if __name__ == '__main__':
    unittest.main()
