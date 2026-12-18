#!/usr/bin/env bash
# Deterministic command-level tests only; never start an emulator or access hardware.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/visual_sdk_install.sh"
source "$(dirname "${BASH_SOURCE[0]}")/prepare_visual_host.sh"
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
image='system-images;android-34;google_apis;x86_64'
export COUNT_FILE="$root/count" ARGS_FILE="$root/args"
sleep() { :; } # Do not wait through backoff in the command-level unit test.

manager="$root/sdkmanager"
cat > "$manager" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
count=0
[[ ! -f "$COUNT_FILE" ]] || read -r count < "$COUNT_FILE"
count=$((count+1))
printf '%s\n' "$count" > "$COUNT_FILE"
printf '%s\n' "$*" >> "$ARGS_FILE"
sdk=${1#--sdk_root=}
if [[ "$MODE" == fail || ( "$MODE" == transient && "$count" -lt 3 ) ]]; then
  echo 'Error reading Zip content from a SeekableByteChannel' >&2
  exit 1
fi
if [[ "$MODE" == incomplete ]]; then exit 0; fi
mkdir -p "$sdk/platform-tools" "$sdk/emulator" "$sdk/system-images/android-34/google_apis/x86_64"
printf '#!/bin/sh\necho adb-version-fixture\n' > "$sdk/platform-tools/adb"
printf '#!/bin/sh\necho emulator-version-fixture\n' > "$sdk/emulator/emulator"
chmod +x "$sdk/platform-tools/adb" "$sdk/emulator/emulator"
printf 'fixture\n' > "$sdk/system-images/android-34/google_apis/x86_64/system.img"
printf 'fixture\n' > "$sdk/system-images/android-34/google_apis/x86_64/source.properties"
SH
chmod +x "$manager"

export MODE=transient
install_visual_sdk "$manager" "$root/retry" "$image" "$root/retry.log"
[[ $(cat "$COUNT_FILE") == 3 ]]
grep -q 'SDK install attempt 3/3' "$root/retry.log"
grep -q 'SDK installer exit status: 1' "$root/retry.log"
grep -q 'Required SDK packages verified after attempt 3' "$root/retry.log"
echo 'PASS: transient archive errors retry, logged attempts, and verify required files'

export MODE=fail
install_visual_sdk "$manager" "$root/retry" "$image" "$root/already.log"
[[ $(cat "$COUNT_FILE") == 3 ]]
grep -q 'already verified' "$root/already.log"
echo 'PASS: verified preinstalled SDK avoids unnecessary downloads'

printf '0\n' > "$COUNT_FILE"
if install_visual_sdk "$manager" "$root/fail" "$image" "$root/fail.log" 2>/dev/null; then
  echo 'Unexpected success from failed SDK provisioning' >&2; exit 1
fi
[[ $(cat "$COUNT_FILE") == 3 ]]
grep -q 'failed after three bounded attempts' "$root/fail.log"
echo 'PASS: permanent archive failure terminates after exactly three attempts'

export MODE=incomplete
printf '0\n' > "$COUNT_FILE"
if install_visual_sdk "$manager" "$root/incomplete" "$image" "$root/incomplete.log" 2>/dev/null; then
  echo 'Unexpected success from incomplete SDK installation' >&2; exit 1
fi
[[ $(cat "$COUNT_FILE") == 3 ]]
grep -q 'Installer exited successfully but packages remain unavailable' "$root/incomplete.log"
echo 'PASS: successful exit alone cannot certify missing SDK packages'

export MODE=success
printf '0\n' > "$COUNT_FILE"
: > "$ARGS_FILE"
printf '#!/bin/sh\nexit 1\n' > "$root/retry/emulator/emulator"
install_visual_sdk "$manager" "$root/retry" "$image" "$root/repair.log"
[[ $(cat "$COUNT_FILE") == 1 ]]
[[ $(cat "$ARGS_FILE") == "--sdk_root=$root/retry emulator" ]]
echo 'PASS: a broken emulator executable requests only the missing package'

printf '0\n' > "$COUNT_FILE"
printf '#!/bin/sh\necho "qemu-system-x86_64: error while loading shared libraries: libpulse.so.0: cannot open shared object file" >&2\nexit 127\n' > "$root/retry/emulator/emulator"
if install_visual_sdk "$manager" "$root/retry" "$image" "$root/host-missing.log" 2>/dev/null; then
  echo 'Unexpected SDK success when host runtime is missing' >&2; exit 1
fi
[[ $(cat "$COUNT_FILE") == 0 ]]
grep -q 'host runtime dependency is missing' "$root/host-missing.log"
echo 'PASS: missing host library fails immediately without retrying the SDK'

printf '  libpulse.so.0 (libc6,x86-64) => /lib/x86_64-linux-gnu/libpulse.so.0\n' > "$root/host-valid"
printf '  libpulse.so.0 (libc6) => /lib/i386-linux-gnu/libpulse.so.0\n  libpulse-simple.so.0 (libc6,x86-64) => /lib/x86_64-linux-gnu/libpulse-simple.so.0\n' > "$root/host-invalid"
visual_host_has_pulse "$root/host-valid"
if visual_host_has_pulse "$root/host-invalid"; then
  echo 'Unexpected host runtime match for wrong architecture/library' >&2; exit 1
fi
echo 'PASS: exact 64-bit runtime library is required'

if (GITHUB_ACTIONS=false RUNNER_OS=Linux RUNNER_ARCH=X64 prepare_visual_host "$root/not-ci" 2>/dev/null); then
  echo 'Unexpected package installation outside CI' >&2; exit 1
fi
[[ ! -e "$root/not-ci" ]]
echo 'PASS: host preparation refuses non-CI package installation'
