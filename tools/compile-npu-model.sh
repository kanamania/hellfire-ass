#!/usr/bin/env bash
# Compiles Google's uncompiled Gemma 4 E2B LiteRT-LM bundle for one Qualcomm SoC (default SM8750, the owner's OnePlus 13s) on this PC.
#   tools/compile-npu-model.sh [--soc SM8750] [--work-dir DIR] [--memory-max 3500M] [--swap-max 0] [--dry-run]
#   --swap-max lets the capped compile spill to disk swap (slow, but fits a PC with little free RAM), e.g. --swap-max 32G.
#   Do not use it with zram-only swap: zram is compressed RAM, so the compile would still take memory from the desktop.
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
QAIRT_VERSION=2.50.0.260828
QAIRT_URL=https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/$QAIRT_VERSION/v$QAIRT_VERSION.zip

soc=SM8750
work_dir="$HOME/.cache/hellfire-ass/npu"
memory_max=3500M
swap_max=0
dry_run=0
usage="Usage: compile-npu-model.sh [--soc SMxxxx] [--work-dir DIR] [--memory-max SIZE] [--swap-max SIZE] [--dry-run]"

die() { echo "compile-npu-model: $*" >&2; exit 2; }

while [ $# -gt 0 ]; do
    case "$1" in
        --soc) [ $# -ge 2 ] || die "--soc needs a value"; soc=$2; shift 2 ;;
        --work-dir) [ $# -ge 2 ] || die "--work-dir needs a value"; work_dir=$2; shift 2 ;;
        --memory-max) [ $# -ge 2 ] || die "--memory-max needs a value"; memory_max=$2; shift 2 ;;
        --swap-max) [ $# -ge 2 ] || die "--swap-max needs a value"; swap_max=$2; shift 2 ;;
        --dry-run) dry_run=1; shift ;;
        -h|--help) echo "$usage"; exit 0 ;;
        *) die "unknown argument: $1. $usage" ;;
    esac
done

soc=${soc^^}
[[ $soc =~ ^SM[0-9]{4}$ ]] || die "--soc must look like SM8845, got: $soc"
[[ $memory_max =~ ^[0-9]+[KMG]$ ]] || die "--memory-max must look like 3500M or 4G, got: $memory_max"
[[ $swap_max =~ ^(0|[0-9]+[KMG])$ ]] || die "--swap-max must be 0 or look like 32G, got: $swap_max"
[ -n "$work_dir" ] || die "--work-dir must not be empty"

lower=${soc,,}
venv="$work_dir/venv"
model="$work_dir/models/$SOURCE_FILE"
qairt_zip="$work_dir/models/v$QAIRT_VERSION.zip"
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

step "2/5 pip install ${PIP_PACKAGES[*]} and $COMPILER_PACKAGE (no deps); then fetch the QAIRT $QAIRT_VERSION SDK (about 2.6 GB) and unpack its x86_64 compiler libraries into the venv"
# TMPDIR on disk: /tmp is often RAM-backed. The SDK package would download the SDK while building and then lose it
# (the wheel is built before the download), so its own download is skipped and the SDK is unpacked here instead.
run env TMPDIR="$work_dir/tmp" SKIP_SDK_DOWNLOAD=1 "$venv/bin/pip" install --quiet "${PIP_PACKAGES[@]}"
run env TMPDIR="$work_dir/tmp" "$venv/bin/pip" install --quiet --no-deps "$COMPILER_PACKAGE"
if [ "$dry_run" = 1 ]; then
    echo "  would run: curl -fsSL -C - --retry 5 --retry-all-errors -o $qairt_zip $QAIRT_URL"
    echo "  would unpack qairt/$QAIRT_VERSION/lib/x86_64-linux-clang from it into the venv's ai_edge_litert_sdk_qualcomm/data"
else
    "$venv/bin/python" -I -c 'import ai_edge_litert_sdk_qualcomm as s, sys; sys.exit(0 if s.path_to_sdk_libs() else 1)' 2>/dev/null || {
        curl -fsSL -C - --retry 5 --retry-all-errors -o "$qairt_zip" "$QAIRT_URL"
        "$venv/bin/python" -I - "$qairt_zip" "qairt/$QAIRT_VERSION/lib/x86_64-linux-clang/" <<'PY'
import pathlib, sys, zipfile
import importlib.util
zip_path, prefix = sys.argv[1:3]
package = pathlib.Path(importlib.util.find_spec("ai_edge_litert_sdk_qualcomm").origin).parent
target = package / "data" / "lib" / "x86_64-linux-clang"
count = 0
with zipfile.ZipFile(zip_path) as z:
    for info in z.infolist():
        if info.filename.startswith(prefix) and not info.is_dir():
            out = target / pathlib.PurePosixPath(info.filename[len(prefix):])
            assert target in out.resolve().parents, info.filename
            out.parent.mkdir(parents=True, exist_ok=True)
            with z.open(info) as src, open(out, "wb") as dst:
                while chunk := src.read(1 << 20):
                    dst.write(chunk)
            out.chmod(info.external_attr >> 16 & 0o777 or 0o644)
            count += 1
print(f"unpacked {count} files into {target}")
PY
    }
    "$venv/bin/python" -I -c 'import ai_edge_litert_sdk_qualcomm as s, sys; sys.exit(0 if (s.path_to_sdk_libs() / "libQnnHtp.so").is_file() else 1)' \
        || die "the QAIRT SDK libraries are missing from the venv; remove $venv and run again"
    rm -f "$qairt_zip"
    # Qualcomm's x86_64 libraries need LLVM's libc++, libc++abi and libunwind (soname .so.1) on the host,
    # and LiteRT's Qualcomm compiler plugin needs libatomic.so.1.
    sdk_libs=$("$venv/bin/python" -I -c 'import ai_edge_litert_sdk_qualcomm as s; print(s.path_to_sdk_libs())')
    plugin=$("$venv/bin/python" -I -c 'import ai_edge_litert, pathlib; print(pathlib.Path(ai_edge_litert.__file__).parent / "vendors/qualcomm/compiler/libLiteRtCompilerPlugin_Qualcomm.so")')
    missing=$(LD_LIBRARY_PATH=$sdk_libs ldd "$sdk_libs/libQnnHtp.so" "$sdk_libs/libHtpPrepare.so" "$plugin" | grep 'not found' || true)
    [ -z "$missing" ] || die "missing host libraries:
$missing
Install LLVM libc++1, libc++abi1 and libunwind plus GCC's libatomic (Debian/Ubuntu: libc++1-19 libc++abi1-19 libunwind-19 libatomic1; Arch: libc++ libc++abi plus an LLVM libunwind.so.1; libatomic comes with gcc-libs), or copy those .so.1 files into $sdk_libs"
fi

step "3/5 download $SOURCE_FILE ($SOURCE_BYTES bytes) at revision $SOURCE_REV and check sha256 $SOURCE_SHA256"
if [ "$dry_run" = 1 ]; then
    echo "  would run: curl -fsSL -C - --retry 5 --retry-all-errors -o $model $url"
else
    curl -fsSL -C - --retry 5 --retry-all-errors -o "$model" "$url"
    actual=$(sha256sum "$model" | cut -d' ' -f1)
    [ "$actual" = "$SOURCE_SHA256" ] || die "sha256 mismatch for $model: $actual"
fi

step "4/5 compile for $soc (qualcomm backend, memory cap $memory_max, swap $swap_max) into $output"
if [ "$dry_run" = 1 ]; then
    echo "  would run: systemd-run --user --scope -p MemoryMax=$memory_max -p MemorySwapMax=$swap_max python -I - $soc $model $output"
else
    cap=()
    if command -v systemd-run >/dev/null; then
        cap=(systemd-run --user --scope --quiet -p "MemoryMax=$memory_max" -p "MemorySwapMax=$swap_max")
    else
        echo "  warning: systemd-run not found, running without a memory cap" >&2
    fi
    started=$(date +%s)
    # memory.peak of the scope's cgroup is read before the scope ends.
    # Intermediate files (about the size of the model) go to the work dir, not a RAM-backed /tmp.
    TMPDIR="$work_dir/tmp" "${cap[@]}" bash -c '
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
