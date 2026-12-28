#!/usr/bin/env bash
# Only a fresh CI emulator, never an attached device or an existing installation.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
pkg=tribixbite.cleverkeys.debug
if adb shell pm path "$pkg" | grep -q '^package:'; then exit 2; fi
adb install -t build/outputs/apk/debug/*x86_64*.apk
python3 - <<'PY'
import struct
from pathlib import Path
forms = ['który','żaba','dalej','pomóc','pomoc']
data = struct.pack('<4sI4sII28x', b'CKDT',2,b'pl',len(forms),48)
for i, word in enumerate(forms):
    raw = word.encode()
    data += struct.pack('<H',len(raw))+raw+bytes([i])
Path('probe.bin').write_bytes(data)
PY
adb push probe.bin /data/local/tmp/spell-probe.bin
adb shell run-as "$pkg" mkdir -p files/langpacks/pl
adb shell "cat /data/local/tmp/spell-probe.bin | run-as $pkg tee files/langpacks/pl/dictionary.bin >/dev/null"
# Wait for the package broadcasts on first boot and verify the system sees this ID.
for attempt in $(seq 1 25); do
  if adb shell dumpsys textservices | grep -q "mId=$pkg/tribixbite.cleverkeys.PolishSpellCheckerService"; then break; fi
  sleep 2
done
sleep 12
ime="$pkg/tribixbite.cleverkeys.CleverKeysService"
adb shell ime enable "$ime"
adb shell ime set "$ime"
adb shell settings get secure default_input_method
# Android's legacy subtype key for locale pl_PL with empty extraValue.
hash=$(python3 - <<'PY'
import ctypes
h = 0
for c in 'pl_PL':
    h = 31*h + ord(c)
print(ctypes.c_int(961 + 31*h).value)
PY
)
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
for round in 1 2; do
  if [ "$round" = 2 ]; then adb shell input keyevent KEYCODE_BACK; sleep 1; fi
  adb shell settings put secure spell_checker_enabled 1
  adb shell settings put secure selected_spell_checker "$pkg/tribixbite.cleverkeys.PolishSpellCheckerService"
  adb shell settings put secure selected_spell_checker_subtype "$hash"
  adb shell settings list secure | grep -i spell
  sleep 2
  adb shell am start -W -n "$pkg/tribixbite.cleverkeys.PolishSpellTestActivity"
  sleep 15
  adb shell settings list secure | grep -i spell
  adb shell dumpsys textservices | grep -Ei 'mId=|Bind|client|current|selected'
  adb shell uiautomator dump /sdcard/spelling.xml
  if [ "$(adb exec-out cat /sdcard/spelling.xml | grep -o 'text="2/2' | wc -l)" -ge 3 ]; then break; fi
done
adb shell uiautomator dump /sdcard/spelling.xml
adb exec-out cat /sdcard/spelling.xml > spelling.xml
adb logcat -d -s AndroidRuntime:E SpellChecker:W TextServicesManager:W | tail -60
python3 - <<'PY'
import xml.etree.ElementTree as ET
nodes = ET.parse('spelling.xml').iter('node')
rows = {n.get('resource-id','').split('/')[-1]:n.get('text') for n in nodes if n.get('text')}
print('PROBE',rows)
for kind in ['local','session','editor']:
    assert rows.get('pl_result_'+kind,'').startswith('2/2'), kind
PY
