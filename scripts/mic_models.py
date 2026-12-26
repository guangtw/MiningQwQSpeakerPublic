"""The live input equipment is now generated with the rest of MQ/FIELD."""
import runpy
import sys
from pathlib import Path

if __name__ == '__main__':
    sys.path.insert(0, str(Path(__file__).resolve().parent/'mq_field'))
    runpy.run_module('build', run_name='__main__')
