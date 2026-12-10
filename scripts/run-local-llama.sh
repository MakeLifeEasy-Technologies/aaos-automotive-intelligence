#!/bin/sh
set -eu

SCRIPT_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
PROJECT_ROOT="$(dirname -- "$SCRIPT_DIR")"
MODEL_PATH="${AAOS_LAB_GGUF_PATH:-$HOME/Downloads/Llama-3.2-3B-Instruct-BF16.gguf}"
LLAMA_CLI="${LLAMA_CPP_CLI:-$PROJECT_ROOT/.runtime/llama-b13132/llama-completion}"
GPU_LAYERS="${LLAMA_CPP_GPU_LAYERS:-0}"

if [ "$#" -eq 0 ]; then
    printf '%s\n' 'Usage: scripts/run-local-llama.sh "your prompt"' >&2
    exit 2
fi
if [ ! -f "$MODEL_PATH" ]; then
    printf 'GGUF model not found: %s\nSet AAOS_LAB_GGUF_PATH to the model file.\n' "$MODEL_PATH" >&2
    exit 1
fi
if [ ! -x "$LLAMA_CLI" ]; then
    printf 'llama.cpp CLI not found: %s\n' "$LLAMA_CLI" >&2
    exit 1
fi

export AAOS_LAB_GGUF_PATH="$MODEL_PATH"
printf 'Model: %s\n' "$AAOS_LAB_GGUF_PATH" >&2
exec "$LLAMA_CLI" -m "$AAOS_LAB_GGUF_PATH" --single-turn --no-display-prompt --simple-io --log-disable -p "$*" -c 2048 -n 256 -ngl "$GPU_LAYERS"
