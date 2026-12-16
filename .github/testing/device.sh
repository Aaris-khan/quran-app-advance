#!/usr/bin/env bash
set -euo pipefail
mkdir -p screenshots
(cd deliverables && sha256sum -c Aaris-Quran-Test-0.5.3.sha256)
apk=deliverables/Aaris-Quran-Test-0.5.3.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose "$apk"
unzip -p "$apk" META-INF/version-control-info.textproto | grep -F "$APP_COMMIT"
curl -fsSL --retry 3 --max-time 150 https://github.com/sundamunda299-rok/quran-app-advance/releases/download/v0.5.2-6968dea8/Aaris-Quran-0.5.2.apk -o "$RUNNER_TEMP/old.apk"
printf '%s  %s\n' f57c0524eda155a8e4042d8a3433b8dca553f114212c3f32aab20df89b3fcadc "$RUNNER_TEMP/old.apk" | sha256sum -c -
img="system-images;android-35;google_apis;x86_64"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
export ANDROID_USER_HOME="$RUNNER_TEMP/android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"

sdkmanager --install emulator platform-tools "$img" > "$RUNNER_TEMP/android-image.log" || { tail -c 1200 "$RUNNER_TEMP/android-image.log"; exit 1; }
echo no | avdmanager create avd -n aaris35 -k "$img" -d pixel_6 --force -p "$ANDROID_AVD_HOME/aaris35.avd"
avdmanager list avd
if [[ ! -s "$ANDROID_AVD_HOME/aaris35.ini" && -s "$ANDROID_AVD_HOME/aaris35.avd/config.ini" ]]; then
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$ANDROID_AVD_HOME/aaris35.avd" > "$ANDROID_AVD_HOME/aaris35.ini"
fi
"$ANDROID_HOME/emulator/emulator" -list-avds | grep -F aaris35
if [[ ! -w /dev/kvm ]]; then
    sudo chown "$(id -u):$(id -g)" /dev/kvm
fi
# Use the guest renderer for custom canvas drawing on a headless runner.
ulimit -c 0
adb start-server
"$ANDROID_HOME/emulator/emulator" -avd aaris35 -no-window -no-audio -no-snapshot -gpu off -feature -Vulkan \
  -no-boot-anim -camera-back none -camera-front none -no-metrics -accel on -cores 2 -memory 3072 > "$RUNNER_TEMP/emulator.log" 2>&1 &
emulator_pid=$!
trap 'if ! kill -0 "$emulator_pid" 2>/dev/null; then tail -n 50 "$RUNNER_TEMP/emulator.log"; fi; adb emu kill >/dev/null 2>&1 || true' EXIT
for i in $(seq 1 120); do
    kill -0 "$emulator_pid" || { tail -n 45 "$RUNNER_TEMP/emulator.log"; exit 1; }
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 2
done
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
adb shell wm size 720x1560
adb shell wm density 300
adb shell input keyevent 82
sleep 4
adb shell settings put secure show_ime_with_hard_keyboard 0
adb install --no-streaming "$RUNNER_TEMP/old.apk"
adb install --no-streaming "$apk"
adb shell pm path com.aaris.quran
adb shell pm path com.aaris.quran.testing
adb shell dumpsys package com.aaris.quran.testing | grep -F 'versionName=0.5.3'
adb logcat -v time -s AndroidRuntime:E ActivityManager:W libc:F > "$RUNNER_TEMP/device.log" &
adb shell am start -W -n com.aaris.quran.testing/com.aaris.quran.MainActivity
python3 .github/testing/search-test.py || { tail -n 30 "$RUNNER_TEMP/device.log"; exit 1; }
adb shell pidof com.aaris.quran.testing
