#!/usr/bin/env bash
# Disposable visual test emulator only. Never connects to a physical device.
set -euo pipefail
out=${1:?evidence directory required}
mkdir -p "$out"
out=$(realpath "$out")
sdk=${ANDROID_HOME:-/usr/local/lib/android/sdk}
manager=$(find "$sdk/cmdline-tools" -type f -name sdkmanager | sort -V | tail -1)
[[ -x "$manager" ]] || { echo 'Android SDK manager not found' >&2; exit 1; }
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
export PATH="$(dirname "$manager"):$sdk/platform-tools:$sdk/emulator:$PATH"
export ANDROID_USER_HOME="${RUNNER_TEMP:?}/studiobox-visual-user"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
name=studiobox-preview
avd_dir="$ANDROID_AVD_HOME/$name.avd"
image='system-images;android-34;google_apis;x86_64'
printf 'SDK: %s\nAVD home: %s\nAVD directory: %s\n' "$sdk" "$ANDROID_AVD_HOME" "$avd_dir" > "$out/emulator-setup.txt"
if ! "$manager" --sdk_root="$sdk" 'platform-tools' 'emulator' "$image" > "$out/sdk-install.log" 2>&1; then
  tail -80 "$out/sdk-install.log" >&2; exit 1
fi
printf 'no\n' | avdmanager create avd --name "$name" --package "$image" --path "$avd_dir" --force >> "$out/emulator-setup.txt" 2>&1
# The prior run generated the AVD in a different SDK user directory. Only repair
# the pointer after verifying the real config exists; do not synthesize a device.
[[ -s "$avd_dir/config.ini" ]] || { echo 'AVD config missing' >&2; exit 1; }
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-34\n' "$avd_dir" > "$ANDROID_AVD_HOME/$name.ini"
emulator -list-avds | tee -a "$out/emulator-setup.txt" | grep -Fx "$name" >/dev/null
if [[ -e /dev/kvm ]]; then sudo chmod a+rw /dev/kvm; fi
if ! emulator -accel-check >> "$out/emulator-setup.txt" 2>&1; then
  echo 'Hardware emulator acceleration unavailable; cannot certify visual rendering on this runner.' >&2
  exit 1
fi
adb start-server
emulator -avd "$name" -port 5554 -no-window -no-audio -no-boot-anim -gpu swiftshader -no-snapshot -accel on -memory 3072 -cores 2 > "$out/emulator.log" 2>&1 &
pid=$!
printf '%s\n' "$pid" > "$out/emulator.pid"
for ((attempt=0; attempt<120; attempt++)); do
  if ! kill -0 "$pid" 2>/dev/null; then
    echo 'Emulator exited before boot' >&2
    tail -80 "$out/emulator.log" >&2
    exit 1
  fi
  boot=$(timeout 8 adb -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
  if [[ "$boot" == 1 ]]; then
    adb -s emulator-5554 shell getprop ro.product.cpu.abilist | tr -d '\r' | tee "$out/device-abis.txt"
    adb -s emulator-5554 shell input keyevent 82
    echo 'Android emulator boot complete'
    exit 0
  fi
  sleep 5
done
echo 'Timed out waiting for Android boot' >&2
tail -80 "$out/emulator.log" >&2
exit 1
