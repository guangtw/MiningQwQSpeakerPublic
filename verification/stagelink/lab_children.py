"""Collect detached browser helpers in a stand-alone lab process, even in init-less containers."""
import os
import sys
import time


def adopt():
    if not sys.platform.startswith('linux'):
        return False
    try:
        import ctypes
        # PR_SET_CHILD_SUBREAPER. Only orphaned descendants of this process are
        # adopted. This never changes the system's init or the user's desktop.
        return ctypes.CDLL(None).prctl(36, 1, 0, 0, 0) == 0
    except (ImportError, AttributeError, OSError):
        return False


def collect(timeout=3):
    """After the command's own children have been joined, drain late helpers."""
    deadline = time.monotonic() + timeout
    count = 0
    while True:
        try:
            pid, _ = os.waitpid(-1, os.WNOHANG)
        except ChildProcessError:
            return count
        if pid:
            count += 1
        elif time.monotonic() < deadline:
            time.sleep(0.05)
        else:
            print('A lab descendant is still running after cleanup', file=sys.stderr)
            return count


def supervise(main):
    # Use at the CLI entry point only. Library users own their own child list.
    enabled = adopt()
    try:
        return main()
    finally:
        if enabled:
            collected = collect()
            if collected:
                print(f'Collected {collected} detached lab helpers', file=sys.stderr)
