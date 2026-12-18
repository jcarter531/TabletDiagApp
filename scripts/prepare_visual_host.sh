#!/usr/bin/env bash
# Prepare only the disposable Linux CI runner; never install on a user's device.

visual_host_has_pulse() {
  grep -Eq '^[[:space:]]*libpulse\.so\.0[[:space:]]+\([^)]*x86-64[^)]*\)[[:space:]]+=>' "$1"
}

prepare_visual_host() {
  local out=$1
  if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_OS:-}" != Linux || "${RUNNER_ARCH:-}" != X64 ]]; then
    echo 'Host package installation is restricted to the disposable x64 Linux CI runner.' >&2
    return 1
  fi
  mkdir -p "$out"
  ldconfig -p > "$out/host-libraries-before.txt"
  : > "$out/host-runtime-install.log"
  if ! visual_host_has_pulse "$out/host-libraries-before.txt"; then
    printf 'Installing required emulator runtime: libpulse0\n' >> "$out/host-runtime-install.log"
    if ! timeout --kill-after=10s 180s sudo apt-get -o Acquire::Retries=3 update >> "$out/host-runtime-install.log" 2>&1 ||
       ! timeout --kill-after=10s 180s sudo apt-get -o Acquire::Retries=3 install -y --no-install-recommends libpulse0 >> "$out/host-runtime-install.log" 2>&1; then
      tail -80 "$out/host-runtime-install.log" >&2
      return 1
    fi
    sudo ldconfig >> "$out/host-runtime-install.log" 2>&1
  else
    printf 'Required 64-bit libpulse.so.0 already available.\n' >> "$out/host-runtime-install.log"
  fi
  ldconfig -p > "$out/host-libraries-after.txt"
  if ! visual_host_has_pulse "$out/host-libraries-after.txt"; then
    echo 'Required 64-bit libpulse.so.0 is still absent from the host linker cache.' | tee -a "$out/host-runtime-install.log" >&2
    return 1
  fi
  printf 'Required 64-bit host runtime verified.\n' >> "$out/host-runtime-install.log"
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  set -euo pipefail
  prepare_visual_host "${1:?evidence directory required}"
fi
