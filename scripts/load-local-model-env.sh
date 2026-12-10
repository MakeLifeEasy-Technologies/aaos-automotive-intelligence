# Source this file in zsh or bash to set the local GGUF model path.
AAOS_LAB_GGUF_PATH="${AAOS_LAB_GGUF_PATH:-$HOME/Downloads/Llama-3.2-3B-Instruct-BF16.gguf}"

if [ ! -f "$AAOS_LAB_GGUF_PATH" ]; then
    printf 'GGUF model not found: %s\n' "$AAOS_LAB_GGUF_PATH" >&2
    return 1 2>/dev/null || exit 1
fi

export AAOS_LAB_GGUF_PATH
printf 'AAOS_LAB_GGUF_PATH=%s\n' "$AAOS_LAB_GGUF_PATH"
