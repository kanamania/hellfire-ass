#!/usr/bin/env bash
# Compiles Google's uncompiled Gemma 4 E2B LiteRT-LM bundle for one Qualcomm SoC (default SM8845, OnePlus 15R) on this PC.
#   tools/compile-npu-model.sh [--soc SM8845] [--work-dir DIR] [--memory-max 3500M] [--dry-run]
# Uses Google's official AOT tooling: ai-edge-litert 2.3.0 (ai_edge_litert.aot compiler plugin, the LiteRT train of the app's dispatch 2.3.2) with the QAIRT 2.50.0.260828 SDK
# that ai-edge-litert-sdk-qualcomm 2.3.0 downloads (about 3 GB, Qualcomm's licence applies), and the litert_lm_npu_compiler module
# from litert-torch 0.10.0 (installed without torch; its package __init__ is stubbed because the compiler does not use torch).
# Result: DIR/out/gemma-4-E2B-it_qualcomm_<soc>.litertlm. Nothing is written to the repository.
set -euo pipefail

SOURCE_REPO=litert-community/gemma-4-E2B-it-litert-lm
SOURCE_REV=0cf3bf1bda4b23e529296ca85ea8ba97807e027c
SOURCE_FILE=gemma-4-E2B-it_NPU_Uncompiled.litertlm
SOURCE_SHA256=b4f86de05f54bda24e8633ef20375b81b3fcc5dace7c6ac9f4269644267ca4aa
SOURCE_BYTES=2614578293
PIP_PACKAGES=(ai-edge-litert==2.3.0 ai-edge-litert-sdk-qualcomm==2.3.0 litert-lm-builder==0.18.0 absl-py tomli)
COMPILER_PACKAGE=litert-torch==0.10.0

soc=SM8845
work_dir="$HOME/.cache/hellfire-ass/npu"
memory_max=3500M
dry_run=0
usage="Usage: compile-npu-model.sh [--soc SMxxxx] [--work-dir DIR] [--memory-max SIZE] [--dry-run]"

die() { echo "compile-npu-model: $*" >&2; exit 2; }

while [ $# -gt 0 ]; do
    case "$1" in
        --soc) [ $# -ge 2 ] || die "--soc needs a value"; soc=$2; shift 2 ;;
        --work-dir) [ $# -ge 2 ] || die "--work-dir needs a value"; work_dir=$2; shift 2 ;;
        --memory-max) [ $# -ge 2 ] || die "--memory-max needs a value"; memory_max=$2; shift 2 ;;
        --dry-run) dry_run=1; shift ;;
        -h|--help) echo "$usage"; exit 0 ;;
        *) die "unknown argument: $1. $usage" ;;
    esac
done

soc=${soc^^}
[[ $soc =~ ^SM[0-9]{4}$ ]] || die "--soc must look like SM8845, got: $soc"
[[ $memory_max =~ ^[0-9]+[KMG]$ ]] || die "--memory-max must look like 3500M or 4G, got: $memory_max"
[ -n "$work_dir" ] || die "--work-dir must not be empty"

lower=${soc,,}
venv="$work_dir/venv"
model="$work_dir/models/$SOURCE_FILE"
output="$work_dir/out/gemma-4-E2B-it_qualcomm_${lower}.litertlm"
url="https://huggingface.co/$SOURCE_REPO/resolve/$SOURCE_REV/$SOURCE_FILE"

step() { echo "STEP $*"; }
run() { if [ "$dry_run" = 1 ]; then echo "  would run: $*"; else "$@"; fi; }

# Runs the compiler with a stub for the torch-importing litert_torch/__init__ only; the compiler module and its configs are Google's own.
compile_py() {
    cat <<'PY'
import sys, types, pathlib, importlib.util
soc, src, dst = sys.argv[1:4]
spec = importlib.util.find_spec("litert_torch")
stub = types.ModuleType("litert_torch")
stub.__path__ = list(spec.submodule_search_locations)
sys.modules["litert_torch"] = stub
from litert_torch.generative.export_hf.experimental.litert_lm_npu_compiler import litert_lm_npu_compiler as c
c.compile_litertlm(input_litertlm=src, output_litertlm=dst, backend="qualcomm", soc_model=soc)
PY
}

step "1/5 python venv in $venv (needs Python 3.11 to 3.14)"
if [ "$dry_run" = 0 ]; then
    python3 -c 'import sys; sys.exit(0 if (3, 11) <= sys.version_info[:2] <= (3, 14) else 1)' || die "python3 3.11 to 3.14 is required"
    mkdir -p "$work_dir/models" "$work_dir/out" "$work_dir/tmp"
    [ -x "$venv/bin/python" ] || python3 -m venv "$venv"
fi

step "2/5 pip install ${PIP_PACKAGES[*]} and $COMPILER_PACKAGE (no deps); the Qualcomm SDK package downloads QAIRT 2.50.0.260828 (about 3 GB) into the venv"
# TMPDIR on disk: /tmp is often RAM-backed and the SDK download is large.
run env TMPDIR="$work_dir/tmp" "$venv/bin/pip" install --quiet "${PIP_PACKAGES[@]}"
run env TMPDIR="$work_dir/tmp" "$venv/bin/pip" install --quiet --no-deps "$COMPILER_PACKAGE"
if [ "$dry_run" = 0 ]; then
    # The SDK package ships without the SDK when its download fails, so check it is really there.
    "$venv/bin/python" -I -c 'import ai_edge_litert_sdk_qualcomm as s, sys; sys.exit(0 if s.path_to_sdk_libs() else 1)' \
        || die "the QAIRT SDK was not downloaded; remove $venv and run again"
fi

step "3/5 download $SOURCE_FILE ($SOURCE_BYTES bytes) at revision $SOURCE_REV and check sha256 $SOURCE_SHA256"
if [ "$dry_run" = 1 ]; then
    echo "  would run: curl -fL -C - -o $model $url"
else
    curl -fL -C - --retry 3 -o "$model" "$url"
    actual=$(sha256sum "$model" | cut -d' ' -f1)
    [ "$actual" = "$SOURCE_SHA256" ] || die "sha256 mismatch for $model: $actual"
fi

step "4/5 compile for $soc (qualcomm backend, memory cap $memory_max) into $output"
if [ "$dry_run" = 1 ]; then
    echo "  would run: systemd-run --user --scope -p MemoryMax=$memory_max -p MemorySwapMax=0 python -I - $soc $model $output"
else
    cap=()
    if command -v systemd-run >/dev/null; then
        cap=(systemd-run --user --scope --quiet -p "MemoryMax=$memory_max" -p MemorySwapMax=0)
    else
        echo "  warning: systemd-run not found, running without a memory cap" >&2
    fi
    started=$(date +%s)
    # memory.peak of the scope's cgroup is read before the scope ends.
    "${cap[@]}" bash -c '
        "$1" -I - "$2" "$3" "$4" <<< "$5"; status=$?
        cg=/sys/fs/cgroup$(cut -d: -f3 /proc/self/cgroup)/memory.peak
        [ -r "$cg" ] && echo "peak memory: $(( $(cat "$cg") / 1048576 )) MiB"
        exit $status' _ "$venv/bin/python" "$soc" "$model" "$output" "$(compile_py)"
    echo "compile time: $(( $(date +%s) - started )) s"
fi

step "5/5 result"
if [ "$dry_run" = 1 ]; then
    echo "  would print size and sha256 of $output"
else
    [ -s "$output" ] || die "no output written"
    echo "file: $output"
    echo "size: $(stat -c %s "$output") bytes"
    echo "sha256: $(sha256sum "$output" | cut -d' ' -f1)"
fi
