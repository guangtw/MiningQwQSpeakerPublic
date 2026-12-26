"""A nested helper must be joined by the lab even when PID 1 never calls wait()."""
from pathlib import Path
import subprocess
import sys
import unittest


@unittest.skipUnless(sys.platform.startswith('linux'), 'Linux subreaper')
class LabChildrenTest(unittest.TestCase):
    def test_double_fork_and_original_result(self):
        # Never adopt a test runner's own children. Run the real CLI boundary.
        code = """
from lab_children import supervise
import os
def run():
    child = os.fork()
    if child == 0:
        if os.fork() == 0:
            os._exit(0)
        os._exit(0)
    os.waitpid(child, 0)
    return 31
raise SystemExit(supervise(run))
"""
        result = subprocess.run([sys.executable, '-B', '-c', code], cwd=Path(__file__).parent,
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 31, result.stderr)
        self.assertIn('Collected 1 detached lab helper', result.stderr)


if __name__ == '__main__':
    unittest.main()
