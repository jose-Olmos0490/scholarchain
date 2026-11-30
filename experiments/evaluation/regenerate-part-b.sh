#!/usr/bin/env bash
# Regenerates every Part B table from frozen raw data (standard library only, no network, no AWS):
#   bash experiments/evaluation/regenerate-part-b.sh <run-id>
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec python3 -B "$here/bin/build_part_b.py" --run-id "${1:?run id required}"
