#!/usr/bin/env bash
# Boots a headless Android 15 emulator on a GitHub-hosted x86_64 machine, or exits 1 with its log.
set -euo pipefail
IMAGE="system-images;android-35;google_apis;x86_64"
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm
tools=$(ls -d "$ANDROID_HOME"/cmdline-tools/*/bin | sort -V | tail -1)
for attempt in 1 2 3; do
  if (yes || true) | timeout 300 "$tools/sdkmanager" emulator platform-tools "$IMAGE" >/dev/null; then break; fi
  if [ "$attempt" = 3 ]; then
    echo "::error::The Android emulator could not be downloaded, so the keyboard was not checked"
    exit 1
  fi
  echo "The download failed on attempt $attempt, trying again"
  sleep 10
done
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$tools/avdmanager" create avd --force -n startup-check -k "$IMAGE" -d pixel_5 >/dev/null
adb="$ANDROID_HOME/platform-tools/adb"
"$adb" start-server
for attempt in 1 2; do
  nohup "$ANDROID_HOME/emulator/emulator" -avd startup-check -no-window -no-audio -no-snapshot -no-boot-anim \
    -no-metrics -gpu swiftshader_indirect -memory 4096 -cores 4 > emulator.log 2>&1 </dev/null &
  for _ in $(seq 90); do
    if [ "$(timeout 5 "$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then
      echo "Booted on attempt $attempt"
      exit 0
    fi
    sleep 2
  done
  pkill -f qemu-system || true
  sleep 5
done
tail -60 emulator.log
echo "::error::The Android emulator did not start, so the keyboard was not checked"
exit 1
