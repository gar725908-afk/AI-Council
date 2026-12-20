#!/usr/bin/env bash
# NEXUS on a real Android system: install the debug APK on the CI emulator,
# run the owner-journey instrumentation test against Ollama on the host,
# then launch the app as a person would and capture screenshots and a video.
# Everything lands in build/emulator-smoke for the workflow to upload.
set -uo pipefail

PKG=ai.hybrid.commandcenter
OUT=build/emulator-smoke
MODEL="${NEXUS_OLLAMA_MODEL:-qwen2.5:0.5b}"
mkdir -p "$OUT/shots"

collect_diagnostics() {
  # Retain the context panel evidence even if a later part of the journey fails.
  for shot in 04_home_ready 04_context_slider 04_context_unlimited 05_chat_answer; do
    if [ ! -s "$OUT/shots/$shot.png" ] && timeout 5 adb shell run-as "$PKG" test -s "files/smoke/$shot.png"; then
      timeout 10 adb exec-out run-as "$PKG" cat "files/smoke/$shot.png" > "$OUT/shots/$shot.png" || true
    fi
  done
  timeout 20 adb logcat -d > "$OUT/logcat.txt" 2>/dev/null || true
  timeout 20 adb shell dumpsys activity exit-info "$PKG" > "$OUT/process-exits.txt" 2>/dev/null || true
  grep -E "FATAL EXCEPTION|Fatal signal|>>> $PKG <<<|lowmemorykiller.*$PKG|JNI DETECTED ERROR" -A 25 "$OUT/logcat.txt" > "$OUT/crashes.txt" || true
  grep -E "JNI DETECTED ERROR|Late-enabling -Xcheck:jni" "$OUT/logcat.txt" | head -20 > "$OUT/checkjni.txt" || true
}
trap collect_diagnostics EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

instrumentation_ok() {
  [ "$2" -eq 0 ] && grep -q '^OK (' "$1" && ! grep -q 'FAILURES!!!\|Process crashed' "$1"
}

adb wait-for-device
# software-rendered CI emulators often show "Pixel Launcher isn't responding";
# hide system error dialogs so they do not cover the app in screenshots
adb shell settings put global hide_error_dialogs 1 || true
adb shell getprop ro.product.cpu.abilist | tee "$OUT/abilist.txt"
adb install -r -t app/build/outputs/apk/debug/app-debug.apk 2>&1 | tee "$OUT/install.txt"
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk 2>&1 | tee -a "$OUT/install.txt"
adb shell pm grant "$PKG" android.permission.RECORD_AUDIO || true

echo "== autonomous local shell and streamed UserService output"
timeout 120 adb shell am instrument -w -e class "$PKG.androidbridge.NexusShellE2ETest" \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/shell-tools.txt"
SHELL_EXIT=${PIPESTATUS[0]}
if ! instrumentation_ok "$OUT/shell-tools.txt" "$SHELL_EXIT"; then
  echo "Shell integration failed — see shell-tools.txt"
  exit 1
fi

echo "== models that are already on the phone (the «found» journey)"
FOUND=false
mkdir -p /tmp/nexus-found
fetch() {
  curl -fsSL --retry 3 -o "/tmp/nexus-found/$2" "$1" && adb push "/tmp/nexus-found/$2" "/sdcard/Download/$2" >/dev/null
}
if ! fetch "https://huggingface.co/ggml-org/gemma-3-270m-it-GGUF/resolve/e7647be17ae1108f2f605ed061ca0608b171afff/gemma-3-270m-it-Q8_0.gguf" gemma-3-270m-it-Q8_0.gguf; then
  echo "Required native context test model could not be downloaded"
  exit 1
fi
if fetch "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf" Qwen3.5-0.8B-Q4_K_M.gguf; then
  FOUND=true
fi

# «Доступ ко всем файлам», as the owner would allow it in Settings
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
echo "== demand-grown native model context"
timeout 600 adb shell am instrument -w -e class "$PKG.nexus.NativeContextE2ETest,$PKG.nexus.MaterialLibraryWindowTest,$PKG.nexus.LiteRtInputTest" \
  -e model /sdcard/Download/gemma-3-270m-it-Q8_0.gguf -e nativeContextRequired true \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/native-context.txt"
CONTEXT_EXIT=${PIPESTATUS[0]}
if ! instrumentation_ok "$OUT/native-context.txt" "$CONTEXT_EXIT"; then
  echo "Native context test failed — see native-context.txt and logcat.txt"
  exit 1
fi
adb logcat -d -s NexusContext:I NexusLlama:I '*:S' > "$OUT/native-context-logcat.txt" || true
echo "== Russian offline voice and selected-folder tools on Android"
adb shell cmd connectivity airplane-mode enable
timeout 300 adb shell am instrument -w -e voiceDocuments true -e class "$PKG.androidbridge.NexusVoiceDocumentE2ETest" \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/voice-documents.txt"
VOICE_DOCUMENTS_EXIT=${PIPESTATUS[0]}
adb shell cmd connectivity airplane-mode disable || true
if [ "$VOICE_DOCUMENTS_EXIT" -ne 0 ] || ! grep -q '^OK (2 tests)' "$OUT/voice-documents.txt"; then
  echo "Voice document test failed — see voice-documents.txt"
  adb logcat -d -t 800 > "$OUT/voice-documents-logcat.txt"
  exit 1
fi
adb shell ls -la /sdcard/Download | tee "$OUT/download-dir.txt"
adb logcat -c || true

echo "== shared agent tool runtime on Android emulator"
adb shell am instrument -w -e class "$PKG.androidbridge.NexusAgentToolRuntimeE2ETest" \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/agent-runtime.txt"
AGENT_EXIT=${PIPESTATUS[0]}
if ! instrumentation_ok "$OUT/agent-runtime.txt" "$AGENT_EXIT"; then
  echo "Agent tool runtime failed — see agent-runtime.txt and logcat.txt"
  exit 1
fi

echo "== instrumentation"
# Keep the same phone layout in dp at a lower software-renderer pixel count.
# Preserve live screenshots and progress even if the CI emulator disconnects.
df -h "$OUT"
free -m
density=$(adb shell wm density | awk '/Physical density:/ {print $3}' | tr -d '\r')
if [[ "$density" =~ ^[0-9]+$ ]]; then
  adb shell wm size 720x1600
  adb shell wm density $(( (density * 2 + 1) / 3 ))
fi
adb logcat -c
mkfifo "$OUT/progress.pipe"
adb logcat -v brief -s NexusSmoke:I AndroidRuntime:E ActivityManager:I libc:F TestRunner:I > "$OUT/progress.pipe" &
log_pid=$!
while IFS= read -r line; do
  echo "$line"
  if [[ "$line" =~ screenshot[[:space:]]([a-z0-9_]+)$ ]]; then
    shot=${BASH_REMATCH[1]}
    timeout 10 adb exec-out run-as "$PKG" cat "files/smoke/$shot.png" > "$OUT/shots/$shot.png" || true
  fi
done < "$OUT/progress.pipe" > "$OUT/screen-progress.txt" 2>&1 &
progress_pid=$!
adb shell am instrument -w \
  -e class "$PKG.NexusSmokeTest" \
  -e notClass "$PKG.NexusSmokeTest#e_meshJourney" \
  -e ollamaUrl "http://10.0.2.2:11434" \
  -e ollamaModel "$MODEL" \
  -e gemma "${NEXUS_GEMMA:-false}" \
  -e found "$FOUND" \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" 2>&1 | tee "$OUT/instrument.txt"
INSTRUMENT_EXIT=${PIPESTATUS[0]}
kill "$log_pid" 2>/dev/null || true
wait "$progress_pid" || true
rm -f "$OUT/progress.pipe"
tail -n 40 "$OUT/screen-progress.txt" || true
if [ "$INSTRUMENT_EXIT" -ne 0 ]; then
  cat /sys/fs/cgroup/memory.events 2>/dev/null || true
  adb get-state || true
fi
df -h "$OUT"
free -m
if ! instrumentation_ok "$OUT/instrument.txt" "$INSTRUMENT_EXIT"; then
  echo "Owner journey failed — see instrument.txt and logcat.txt"
  exit 1
fi

echo "== local on-device inference with Android network disabled"
adb shell cmd connectivity airplane-mode enable
sleep 3
AIRPLANE_STATE=$(adb shell settings get global airplane_mode_on | tr -d '\r')
if [ "$AIRPLANE_STATE" != "1" ]; then
  adb shell cmd connectivity airplane-mode disable || true
  echo "Android emulator did not enter airplane mode"
  exit 1
fi
adb shell am instrument -w -e offline true -e class "$PKG.NexusSmokeTest#f_offlineOnDeviceAnswer" \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$OUT/offline-instrument.txt" 2>&1
OFFLINE_EXIT=$?
cat "$OUT/offline-instrument.txt"
adb shell cmd connectivity airplane-mode disable || true
if ! instrumentation_ok "$OUT/offline-instrument.txt" "$OFFLINE_EXIT"; then
  echo "Local on-device inference failed with network disabled — see offline-instrument.txt"
  exit 1
fi

echo "== llama.cpp engine lifecycle: load / answer / cancel / free (debuggable app: CheckJNI is on)"
timeout 1500 adb shell am instrument -w -e class "$PKG.nexus.NativeLifecycleTest" \
  -e model /sdcard/Download/gemma-3-270m-it-Q8_0.gguf \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$OUT/native-lifecycle.txt" 2>&1
NATIVE_EXIT=$?
cat "$OUT/native-lifecycle.txt"
if ! instrumentation_ok "$OUT/native-lifecycle.txt" "$NATIVE_EXIT"; then
  echo "Native lifecycle failed — see native-lifecycle.txt and logcat.txt"
  exit 1
fi

echo "== NEXUS Mesh: this emulator + a second node on the CI host"
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell run-as "$PKG" rm -f files/mesh-link.txt files/mesh-done.txt || true
# capped: a hung UI test must not hold the job until the workflow timeout
timeout 1800 adb shell am instrument -w -e class "$PKG.NexusSmokeTest#e_meshJourney" -e mesh true \
  "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$OUT/mesh-instrument.txt" 2>&1 &
MESH_PID=$!
LINK=""
for i in $(seq 1 120); do
  # only a real link counts: before the file exists, run-as prints an error message instead
  CANDIDATE=$(adb exec-out run-as "$PKG" cat files/mesh-link.txt 2>/dev/null | tr -d '\r\n ')
  case "$CANDIDATE" in nexus-mesh:1:*) LINK="$CANDIDATE"; break ;; esac
  sleep 5
done
if [ -n "$LINK" ]; then
  adb forward tcp:47811 tcp:47811
  MESH_LINK="$LINK" MESH_TARGET="127.0.0.1:47811" MESH_OUT="$PWD/$OUT/mesh-result.txt" \
    gradle --no-daemon -q -Pnexus.emulatorAbi=true :app:testDebugUnitTest --tests "ai.hybrid.commandcenter.mesh.MeshHostPeerE2E" \
    > "$OUT/mesh-host.txt" 2>&1 || echo "HOST PEER FAILED" >> "$OUT/mesh-host.txt"
  cp app/build/test-results/testDebugUnitTest/TEST-ai.hybrid.commandcenter.mesh.MeshHostPeerE2E.xml "$OUT/" 2>/dev/null || true
else
  echo "the phone never published an invite" > "$OUT/mesh-host.txt"
fi
wait $MESH_PID
cat "$OUT/mesh-result.txt" 2>/dev/null || true

echo "== collect test screenshots"
for f in $(adb shell run-as "$PKG" ls files/smoke 2>/dev/null | tr -d '\r'); do
  adb exec-out run-as "$PKG" cat "files/smoke/$f" > "$OUT/shots/$f"
done
ls -la "$OUT/shots" || true

echo "== live launch (real animations, real rendering)"
adb shell am force-stop "$PKG" || true
adb shell am start -W -n "$PKG/.MainActivity" | tee "$OUT/launch.txt"
sleep 10
adb exec-out screencap -p > "$OUT/shots/20_live_chat.png" || true

# open a new chat so the big hologram greets on the bridge
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
if [ -f "$OUT/ui.xml" ]; then
  python3 - "$OUT/ui.xml" > "$OUT/tap.txt" <<'PY' || true
import re, sys
xml = open(sys.argv[1], encoding="utf-8").read()
m = re.search(r'content-desc="Новый чат"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if m:
    x1, y1, x2, y2 = map(int, m.groups())
    print((x1 + x2) // 2, (y1 + y2) // 2)
PY
  if [ -s "$OUT/tap.txt" ]; then
    adb shell input tap $(cat "$OUT/tap.txt")
    sleep 6
  fi
fi
adb exec-out screencap -p > "$OUT/shots/21_live_home.png" || true
adb shell screenrecord --time-limit 12 --bit-rate 6000000 /sdcard/nexus-live.mp4 || true
adb pull /sdcard/nexus-live.mp4 "$OUT/nexus-live.mp4" >/dev/null 2>&1 || true

collect_diagnostics
if grep -q "FAILURES!!!" "$OUT/mesh-instrument.txt" || ! grep -q "^OK (" "$OUT/mesh-instrument.txt" || grep -q "HOST PEER FAILED" "$OUT/mesh-host.txt"; then
  echo "NEXUS Mesh journey failed — see mesh-instrument.txt, mesh-host.txt and mesh-result.txt"
  exit 1
fi
if grep -q "JNI DETECTED ERROR" "$OUT/checkjni.txt"; then
  echo "CheckJNI caught a JNI misuse — see checkjni.txt and logcat.txt"
  exit 1
fi
if grep -Fq -e "Process: $PKG" -e ">>> $PKG <<<" -e "Kill '$PKG'" "$OUT/crashes.txt"; then
  echo "The app crashed during the live launch — see crashes.txt"
  exit 1
fi
echo "NEXUS emulator smoke: OK"
