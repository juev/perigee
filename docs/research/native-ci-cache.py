#!/usr/bin/env python3
"""Read native cache timings and counters from completed Perigee CI runs."""

import json
import re
import subprocess
import sys
from datetime import datetime


def gh(*args):
    return subprocess.check_output(['gh', 'run', 'view', '-R', 'juev/perigee', *args], text=True)


if len(sys.argv) < 2:
    sys.exit('usage: python3 docs/research/native-ci-cache.py RUN_ID [RUN_ID ...]')

for run_id in sys.argv[1:]:
    run = json.loads(gh(run_id, '--json', 'attempt,headSha,jobs,url'))
    job, = (item for item in run['jobs'] if item['name'] == 'Build, lint, unit tests')
    if job['status'] != 'completed':
        sys.exit(f"build job for {run['url']} is {job['status']}")
    print(f"{run['url']} attempt {run['attempt']} at {run['headSha']}", flush=True)
    for step in [job, *job['steps']]:
        if step is job or re.search(r'native (compiler cache|object files)|Build both flavors', step['name']):
            seconds = int((datetime.fromisoformat(step['completedAt']) - datetime.fromisoformat(step['startedAt'])).total_seconds())
            print(f"  {step['name']}: {seconds}s ({step['conclusion']})")
    log = gh(run_id, '--job', str(job['databaseId']), '--log')
    rows = dict.fromkeys(re.findall(
        r'Z\s+(Cache (?:restored from|saved with) key: perigee-ccache[^\n]+|'
        r'(?:Cacheable calls|Hits|Misses|Uncacheable calls):[^\n]+|'
        r'\d+ (?:engine_jni|lvrend)\.cpp (?:cache_miss|direct_cache_hit|preprocessed_cache_hit))', log
    ))
    for row in rows:
        print(f'  {row}')
