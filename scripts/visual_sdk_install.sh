#!/usr/bin/env bash
# SDK bootstrap for a disposable visual-evidence runner. No device operations.

visual_sdk_missing_packages() {
  local sdk=$1 image=$2 log=$3
  local image_dir="$sdk/${image//;/\/}"
  local emulator_version
  if [[ ! -x "$sdk/platform-tools/adb" ]] ||
      ! timeout 15s "$sdk/platform-tools/adb" version >> "$log" 2>&1; then
    printf '%s\n' 'platform-tools'
  fi
  if [[ ! -x "$sdk/emulator/emulator" ]]; then
    printf '%s\n' 'emulator'
  elif emulator_version=$(timeout 15s "$sdk/emulator/emulator" -version 2>&1); then
    printf '%s\n' "$emulator_version" >> "$log"
  else
    printf '%s\n' "$emulator_version" >> "$log"
    if [[ "$emulator_version" == *'error while loading shared libraries:'* ]]; then
      printf 'Emulator host runtime dependency is missing; retrying SDK archives will not repair the OS library.\n' >> "$log"
      return 1
    fi
    printf '%s\n' 'emulator'
  fi
  if [[ ! -s "$image_dir/system.img" || ! -s "$image_dir/source.properties" ]]; then
    printf '%s\n' "$image"
  fi
}

install_visual_sdk() {
  local manager=$1 sdk=$2 image=$3 log=$4
  local attempt status missing_output
  local -a missing
  : > "$log"
  for attempt in 1 2 3; do
    printf '\nSDK readiness check %s/3\n' "$attempt" >> "$log"
    if ! missing_output=$(visual_sdk_missing_packages "$sdk" "$image" "$log"); then
      printf 'SDK readiness inspection failed.\n' >> "$log"
      tail -80 "$log" >&2
      return 1
    fi
    if [[ -z "$missing_output" ]]; then
      printf 'Required SDK packages already verified.\n' >> "$log"
      return 0
    fi
    mapfile -t missing <<< "$missing_output"
    printf 'SDK install attempt %s/3: %s\n' "$attempt" "${missing[*]}" >> "$log"
    if timeout --kill-after=10s 180s "$manager" --sdk_root="$sdk" "${missing[@]}" >> "$log" 2>&1; then
      if ! missing_output=$(visual_sdk_missing_packages "$sdk" "$image" "$log"); then
        printf 'SDK readiness inspection failed after installation.\n' >> "$log"
        tail -80 "$log" >&2
        return 1
      fi
      if [[ -z "$missing_output" ]]; then
        printf 'Required SDK packages verified after attempt %s.\n' "$attempt" >> "$log"
        return 0
      fi
      mapfile -t missing <<< "$missing_output"
      printf 'Installer exited successfully but packages remain unavailable: %s\n' "${missing[*]}" >> "$log"
    else
      status=$?
      printf 'SDK installer exit status: %s\n' "$status" >> "$log"
    fi
    if (( attempt < 3 )); then
      sleep "$((attempt * 5))"
    fi
  done
  printf 'SDK provisioning failed after three bounded attempts.\n' >> "$log"
  tail -80 "$log" >&2
  return 1
}
