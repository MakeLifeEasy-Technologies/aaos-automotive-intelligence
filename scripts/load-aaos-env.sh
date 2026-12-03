# Source this file in Terminal after mounting the AAOS_LAB drive.
# It performs read-only diskutil checks and exports paths into the current shell.

AAOS_LAB_ROOT="/Volumes/AAOS_LAB"

if [ ! -d "$AAOS_LAB_ROOT" ]; then
    printf '%s\n' "AAOS_LAB volume is not mounted at $AAOS_LAB_ROOT" >&2
    return 1 2>/dev/null || exit 1
fi

AAOS_DISK_INFO="$(diskutil info "$AAOS_LAB_ROOT" 2>/dev/null)"
if [ -z "$AAOS_DISK_INFO" ]; then
    printf '%s\n' "diskutil could not inspect $AAOS_LAB_ROOT" >&2
    return 1 2>/dev/null || exit 1
fi

AAOS_LAB_VOLUME_UUID="$(printf '%s\n' "$AAOS_DISK_INFO" | awk -F: '/Volume UUID:/ { sub(/^[[:space:]]+/, "", $2); print $2; exit }')"
AAOS_LAB_DEVICE_IDENTIFIER="$(printf '%s\n' "$AAOS_DISK_INFO" | awk -F: '/Device Identifier:/ { sub(/^[[:space:]]+/, "", $2); print $2; exit }')"
AAOS_LAB_FILESYSTEM="$(printf '%s\n' "$AAOS_DISK_INFO" | awk -F: '/File System Personality:/ { sub(/^[[:space:]]+/, "", $2); print $2; exit }')"

AAOS_EXPECTED_UUID_FILE="$AAOS_LAB_ROOT/config/volume.uuid"
if [ ! -f "$AAOS_EXPECTED_UUID_FILE" ]; then
    printf '%s\n' "Missing enrolled volume UUID: $AAOS_EXPECTED_UUID_FILE" >&2
    return 1 2>/dev/null || exit 1
fi
AAOS_EXPECTED_VOLUME_UUID="$(tr -d '\r\n' < "$AAOS_EXPECTED_UUID_FILE")"
if [ -z "$AAOS_LAB_VOLUME_UUID" ] || [ "$AAOS_LAB_VOLUME_UUID" != "$AAOS_EXPECTED_VOLUME_UUID" ]; then
    printf '%s\n' "Mounted volume UUID does not match the enrolled AAOS_LAB drive" >&2
    printf 'Expected: %s\nDetected: %s\n' "$AAOS_EXPECTED_VOLUME_UUID" "$AAOS_LAB_VOLUME_UUID" >&2
    return 1 2>/dev/null || exit 1
fi
if [ "$AAOS_LAB_FILESYSTEM" != "ExFAT" ]; then
    printf 'Unexpected filesystem: %s (expected ExFAT)\n' "$AAOS_LAB_FILESYSTEM" >&2
    return 1 2>/dev/null || exit 1
fi

ANDROID_HOME="$AAOS_LAB_ROOT/android-sdk"
ANDROID_SDK_ROOT="$ANDROID_HOME"
ANDROID_USER_HOME="$AAOS_LAB_ROOT/android-user"
ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
GRADLE_USER_HOME="$AAOS_LAB_ROOT/gradle"
OLLAMA_MODELS="$AAOS_LAB_ROOT/AI/models/llm/ollama"
AAOS_DATA_ROOT="$AAOS_LAB_ROOT/Storage"
AAOS_PYTHON_ENV="$AAOS_LAB_ROOT/Tools/python-env"
PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"

export AAOS_LAB_ROOT AAOS_LAB_VOLUME_UUID AAOS_LAB_DEVICE_IDENTIFIER AAOS_LAB_FILESYSTEM
export ANDROID_HOME ANDROID_SDK_ROOT ANDROID_USER_HOME ANDROID_AVD_HOME GRADLE_USER_HOME
export OLLAMA_MODELS AAOS_DATA_ROOT AAOS_PYTHON_ENV PATH

printf 'AAOS_LAB mounted and verified\n'
printf 'Volume UUID: %s\n' "$AAOS_LAB_VOLUME_UUID"
printf 'Current device identifier: %s\n' "$AAOS_LAB_DEVICE_IDENTIFIER"
printf 'Filesystem: %s\n' "$AAOS_LAB_FILESYSTEM"
printf 'Workspace: %s/workspace/aaos-edge-lab\n' "$AAOS_LAB_ROOT"
