#!/usr/bin/env bash
set -euo pipefail
# Offline, synthetic selector experiment. Outputs remain outside Git.
if [[ $# -lt 2 || $# -gt 3 ]]; then
  echo 'Usage: inkpilot-exact-selector-benchmark.sh MODEL.gguf PRIVATE_OUTPUT_DIR [COUNT_1_TO_120]' >&2
  exit 2
fi
root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
model=$(realpath "$1")
out=$(realpath -m "$2")
count=${3:-120}
[[ $count =~ ^[0-9]+$ && $count -ge 1 && $count -le 120 ]] || { echo 'COUNT must be 1..120' >&2; exit 2; }
[[ -f "$model" && ! -L "$model" ]] || { echo 'Model must be an existing regular file' >&2; exit 2; }
[[ "$out" != "$root" && "$out" != "$root/"* ]] || { echo 'Raw replies must stay outside the Git worktree' >&2; exit 2; }
sha=$(sha256sum "$model" | cut -d' ' -f1)
python3 - "$root" "$sha" <<'PY'
import sys
sys.path.insert(0, sys.argv[1] + '/scripts')
from inkpilot_exact_selector_benchmark import MODELS
if sys.argv[2] not in MODELS:
    raise SystemExit('Model SHA-256 is not in the audited text-variant inventory')
PY
umask 077
mkdir -p "$out"
bin=${INKPILOT_BENCH_BIN:-}
if [[ -z "$bin" ]]; then
  source_dir=${INKPILOT_LLAMA_SOURCE_DIR:-}
  [[ -f "$source_dir/CMakeLists.txt" ]] || { echo 'Set INKPILOT_LLAMA_SOURCE_DIR to pinned cached source' >&2; exit 2; }
  cmake_bin=${INKPILOT_CMAKE:-cmake}
  ninja_bin=${INKPILOT_NINJA:-ninja}
  "$cmake_bin" -S "$root/local-inference/src/main/cpp" -B "$out/host-build" \
    -DFETCHCONTENT_SOURCE_DIR_LLAMA_CPP="$source_dir" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_MAKE_PROGRAM="$ninja_bin" -G Ninja
  "$cmake_bin" --build "$out/host-build" --target inkpilot-model-qualification -j 2
  bin="$out/host-build/inkpilot-model-qualification"
fi
[[ -x "$bin" ]] || { echo 'Native qualification binary missing' >&2; exit 2; }
python3 "$root/scripts/inkpilot_exact_selector_benchmark.py" cases "$out/cases.jsonl"
head -n "$count" "$out/cases.jsonl" > "$out/sample-input.jsonl"
timeout "$((count * 125 + 180))" "$bin" "$model" < "$out/sample-input.jsonl" > "$out/raw-replies.jsonl"
python3 "$root/scripts/inkpilot_exact_selector_benchmark.py" score "$out/raw-replies.jsonl" "$sha" "$out/report.json" --count "$count"
python3 - "$bin" "$out" <<'PY'
import hashlib, json, pathlib, sys
binary = pathlib.Path(sys.argv[1])
folder = pathlib.Path(sys.argv[2])
report_path = folder / 'report.json'
report = json.loads(report_path.read_text())
for field, name in [('inputCorpusSha256', 'cases.jsonl'), ('sampleCorpusSha256', 'sample-input.jsonl')]:
    digest = hashlib.sha256((folder / name).read_bytes()).hexdigest()
    if report[field] != digest:
        raise SystemExit('Scored selector corpus differs from native input')
report['engineSha256'] = hashlib.sha256(binary.read_bytes()).hexdigest()
report_path.write_text(json.dumps(report, indent=2) + '\n')
print(f"{report['variant']}: {report['sampleCount']}/{report['plannedCaseCount']} synthetic turns; "
      f"{report['scopeAcceptedCount']} exact scoped labels, {report['riskyHeldQuestionCount']} risk misroutes; "
      "human review PENDING, beta qualification false.")
PY

