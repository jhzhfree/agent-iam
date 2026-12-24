"""Read-only scheduled inventory. Only publish complete reports."""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
from http.client import HTTPException

import asset_sync


def refresh(config, directory):
    if not config.get('workflow_sources') or 'previous' in config:
        raise ValueError('expected workflow sources and automatic comparison')
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    target = directory/'workflow-report.json'
    if target.exists():
        config = dict(config,previous=target)
    result = asset_sync.run(config)
    result['collected_at'] = datetime.now(timezone.utc).isoformat()
    content = json.dumps(result,ensure_ascii=False,indent=2).encode()
    if len(content)>8388608:
        raise ValueError('report exceeds console limit')
    with tempfile.TemporaryDirectory(dir=directory) as work:
        staged = Path(work)/'snapshot'
        with staged.open('xb') as output:
            os.chmod(staged,0o600)
            output.write(content)
            output.flush()
            os.fsync(output.fileno())
        os.replace(staged,target)
    return 2 if result['gaps'] or result['workflow_reviews'] else 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('config')
    parser.add_argument('directory',type=Path)
    args = parser.parse_args()
    try:
        sys.exit(refresh(asset_sync.read(args.config),args.directory))
    except (sqlite3.Error,OSError,ValueError,KeyError,AttributeError,TypeError,HTTPException) as exc:
        sys.exit('Workflow collection failed ('+type(exc).__name__+'). Check sources and last report time.')
