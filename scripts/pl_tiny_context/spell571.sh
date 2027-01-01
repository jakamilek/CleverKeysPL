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
forms = ['który','żaba','dalej','pomóc','pomoc','za','kilka','minut','kot','koty','która','którą','pot','na','ma','ja','panie','psa','panią','pisanie','pisania','ba','NBA','NSA','mą','panien','panienko','podał','padał','podać','padać','przyjdę','przyjadę','pisał','pisać','podanie','podania','rękę','tekę']
data = struct.pack('<4sI4sII28x', b'CKDT',2,b'pl',len(forms),48)
for i, word in enumerate(forms):
    raw = word.encode()
    data += struct.pack('<H',len(raw))+raw+bytes([i])
Path('probe.bin').write_bytes(data)
PY
adb push probe.bin /data/local/tmp/spell-probe.bin
adb shell run-as "$pkg" mkdir -p files/langpacks/pl
adb shell "cat /data/local/tmp/spell-probe.bin | run-as $pkg tee files/langpacks/pl/dictionary.bin >/dev/null"
# Configure the newly installed debug IME before its first preference migration.
cat > pl-prefs.xml <<'XML'
<?xml version="1.0" encoding="utf-8" standalone="yes" ?>
<map>
    <string name="pref_primary_language">pl</string>
    <string name="swipe_engine_mode">polish_hybrid</string>
    <boolean name="swipe_typing_enabled" value="true" />
    <boolean name="on_device_learning_enabled" value="true" />
    <boolean name="polish_gesture_observation" value="true" />
    <boolean name="word_prediction_enabled" value="true" />
    <boolean name="polish_selected_spelling" value="true" />
    <boolean name="next_word_prediction_enabled" value="true" />
</map>
XML
adb push pl-prefs.xml /data/local/tmp/pl-prefs.xml
adb shell run-as "$pkg" mkdir -p shared_prefs
adb shell "cat /data/local/tmp/pl-prefs.xml | run-as $pkg tee shared_prefs/${pkg}_preferences.xml >/dev/null"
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

# Enable the local classifier from the actual settings screen. No editor data
# is collected: only the fixed four public examples in the self-test.
python3 - <<'PY'
import re, subprocess, xml.etree.ElementTree as ET
nodes = list(ET.parse('spelling.xml').iter('node'))
assert any('SGJP 4925425' in n.get('text','') for n in nodes)
switch = next(n for n in nodes if n.get('resource-id','').endswith('/pl_context'))
assert switch.get('checked') == 'false', switch.attrib
x,y,X,Y = map(int,re.findall(r'\d+',switch.get('bounds')))
subprocess.run(['adb','shell','input','tap',str((x+X)//2),str((y+Y)//2)],check=True)
PY
sleep 6
adb shell uiautomator dump /sdcard/context.xml
adb exec-out cat /sdcard/context.xml > context.xml
adb shell dumpsys meminfo "$pkg:pl_spell" | grep -E 'TOTAL PSS|TOTAL RSS|Java Heap|Native Heap' || true
python3 - <<'PY'
import xml.etree.ElementTree as ET
nodes = list(ET.parse('context.xml').iter('node'))
rows = {n.get('resource-id','').split('/')[-1]:n.get('text') for n in nodes if n.get('text')}
print('PL58 Android service',rows.get('pl_result_local'),rows.get('pl_result_session'),rows.get('pl_result_context'))
assert rows.get('pl_result_context','').startswith('4/4'), rows
assert 'SGJP 4925425' in rows.get('pl_result_local',''), rows
assert rows.get('pl_result_session','').startswith('2/2'), rows
PY

# Replace the APK with a diagnostic editor still open. Keep settings, pack and
# Android selection intact. Do not repair the binding from the shell.
adb install -r -t build/outputs/apk/debug/*x86_64*.apk
sleep 5
adb shell am start -W -n "$pkg/tribixbite.cleverkeys.PolishSpellTestActivity"
sleep 15
adb shell uiautomator dump /sdcard/updated.xml
adb exec-out cat /sdcard/updated.xml > updated.xml
adb shell dumpsys textservices | grep -Ei 'mId=|mConnected=|mSpellChecker=|Pending Request' || true
python3 - <<'PY'
import xml.etree.ElementTree as ET
nodes = list(ET.parse('updated.xml').iter('node'))
rows = {n.get('resource-id','').split('/')[-1]:n.get('text') for n in nodes if n.get('text')}
print('PL59 after replacement',rows)
for kind in ['local','session','editor']:
    assert rows.get('pl_result_'+kind,'').startswith('2/2'), kind
assert rows.get('pl_result_context','').startswith('4/4'), rows
assert any(n.get('resource-id','').endswith('/pl_context') and n.get('checked') == 'true' for n in nodes)
PY

# Test the independent strip with Android spell checking OFF in a real Compose field.
adb shell run-as "$pkg" grep 'polish_selected_spelling' "shared_prefs/${pkg}_preferences.xml" || true
adb shell settings put secure spell_checker_enabled 0
adb shell settings put secure show_ime_with_hard_keyboard 1
adb shell wm size 900x1920
adb shell wm density 275
sleep 2
adb shell input keyevent KEYCODE_BACK
adb shell am start -W -n "$pkg/tribixbite.cleverkeys.LauncherActivity"
sleep 3
trap 'adb logcat -d -s AndroidRuntime:E PredictionCoordinator:D CleverKeysService:D DictionaryManager:D | tail -35' ERR
python3 - <<'PY'
import re, struct, subprocess as sp, time, xml.etree.ElementTree as ET
def adb(*args):
    return sp.check_output(['adb',*map(str,args)])
def shell(*args):
    return adb('shell',*args)
def field():
    shell('uiautomator','dump','/sdcard/strip.xml')
    nodes = list(ET.fromstring(adb('exec-out','cat','/sdcard/strip.xml')).iter('node'))
    candidates = [n for n in nodes if n.get('class')=='android.widget.EditText']
    if not candidates:
        print('STRIP visible', [(n.get('class'),n.get('text','')[:50],n.get('bounds')) for n in nodes][-14:])
        return None
    return candidates[0]
def tap_mark():
    time.sleep(2)
    # The emulator can disconnect while streaming the raw framebuffer.
    # Retry only truncated transfers. A missing button in a complete frame fails.
    for attempt in range(3):
        try:
            raw = adb('exec-out','screencap')
            if len(raw) >= 16:
                w,h,fmt = struct.unpack_from('<III',raw)
                if (w,h)==(900,1920) and len(raw) >= w*h*4+12:
                    break
        except sp.CalledProcessError:
            pass
        print('STRIP incomplete framebuffer',attempt)
        time.sleep(2)
    else:
        raise AssertionError('No complete emulator framebuffer')
    assert fmt in (1,2), (w,h,fmt)
    pixels = raw[-w*h*4:]
    # Find the first opaque mint action, independent of display density or translation.
    # Allow compositor rounding and minor alpha blending of the IME window.
    region = re.compile(b'(?:[\xa2-\xc9][\xe0-\xff][\xc7-\xf5].){14,}',re.S)
    runs = [m for m in region.finditer(pixels) if m.start()%4==0 and m.start()//4//w>h//3]
    if not runs:
        import collections
        print('STRIP colors',collections.Counter(pixels[i:i+4].hex() for i in range(w*h*2,len(pixels),4)).most_common(24))
        windows = shell('uiautomator','dump','--windows','/sdcard/all.xml')
        print('STRIP windows',windows[:120])
        try:
            root = ET.fromstring(adb('exec-out','cat','/sdcard/all.xml'))
            for v in root.iter('node'):
                if v.get('text') or v.get('content-desc'):
                    print('VIEW',v.get('text','')[:50],v.get('content-desc','')[:50],v.get('bounds'))
        except ET.ParseError:
            pass
        print('STRIP geometry', [x.strip()[:190] for x in shell('dumpsys','window','windows').decode(errors='replace').splitlines() if 'InputMethod' in x or 'mFrame=' in x][-17:])
        # Representative pixels in the keyboard area for diagnostics.
        for y in range(h//2,h,20):
            print(y,' '.join(pixels[(y*w+x)*4:(y*w+x)*4+3].hex() for x in range(25,w,100)))
    if not runs:
        print('STRIP no correction surface',w,h,shell('dumpsys','input_method').decode(errors='replace').split('mInputShown=')[-1][:80])
        print('STRIP service',shell('dumpsys','activity','services','tribixbite.cleverkeys.debug').decode(errors='replace')[:1400])
        raise AssertionError('no correction button')
    p = max(runs,key=lambda m:m.end()-m.start())
    x,y = p.start()//4%w,p.start()//4//w
    print('STRIP tap',x+10,y)
    shell('input','tap',x+10,y+3)
    time.sleep(1)
edit = field()
if edit is None:
    shell('input','swipe',410,1520,410,330,450)
    time.sleep(2)
    edit = field()
assert edit is not None
x,y,X,Y = map(int,re.findall(r'\d+',edit.get('bounds')))
shell('input','tap',(x+X)//2,(y+Y)//2)
time.sleep(3)
shell('input','text','ktury%srzaba')
time.sleep(1)
print('STRIP before',field().attrib)
print('STRIP ime',shell('dumpsys','input_method').decode(errors='replace').partition('mInputShown=')[2][:100])
def select_five(direction):
    for _ in range(5):
        # A zero-duration chord may release Shift before Compose extends the selection.
        shell('input','keycombination','-t','80','KEYCODE_SHIFT_LEFT','KEYCODE_DPAD_'+direction)
        time.sleep(0.10)
    print('STRIP selection state', [s.strip()[:190] for s in shell('dumpsys','input_method').decode(errors='replace').splitlines() if 'SelStart' in s or 'SelEnd' in s or 'mSelection' in s][-6:])
    print('STRIP selected',direction,field().attrib)
    print('STRIP selection bound', 'PolishStripService' in shell('dumpsys','activity','services','tribixbite.cleverkeys.debug').decode())
assert 'PolishStripService' not in shell('dumpsys','activity','services','tribixbite.cleverkeys.debug').decode()
print('STRIP idle typing did not bind the optional service')
def inspect(label):
    time.sleep(1.7)
    shell('uiautomator','dump','--windows','/sdcard/line.xml')
    nodes = list(ET.fromstring(adb('exec-out','cat','/sdcard/line.xml')).iter('node'))
    print('PL60',label,[(n.get('text') or n.get('content-desc'),n.get('bounds')) for n in nodes
        if n.get('package')=='tribixbite.cleverkeys.debug' and (n.get('text') or n.get('content-desc')) and
        (len(n.get('text') or n.get('content-desc'))>1 or n.get('text')=='×')][-28:])
    return nodes
def bounds(n):
    return list(map(int,re.findall(r'\d+',n.get('bounds'))))
def touch(n,dx=None):
    a,b,c,d=bounds(n)
    shell('input','tap',(a+c)//2 if dx is None else a+dx,(b+d)//2)
def row(nodes,needle):
    return next(n for n in nodes if needle in n.get('text','') and n.get('class')=='android.widget.TextView')
def verify(expected):
    actual=field().get('text')
    print('PL60 verified',actual)
    assert actual==expected,(actual,expected)
def undo_edit(expected):
    nodes=inspect('undo')
    touch(row(nodes,'Undo'))
    time.sleep(1)
    verify(expected)
nodes=inspect('standalone')
def expander(nodes):
    return next(n for n in nodes if n.get('content-desc')=='Expand text preview')
touch(expander(nodes))
nodes=inspect('expanded')
assert not any(n.get('content-desc')=='Expand text preview' for n in nodes)
touch(next(n for n in nodes if n.get('content-desc')=='Collapse text preview'))
nodes=inspect('collapsed')
assert expander(nodes) is not None
def hold(n,dx):
    a,b,c,d=bounds(n)
    shell('input','swipe',a+dx,(b+d)//2,a+dx,(b+d)//2,780)
verify('który rzaba')
touch(row(nodes,'który rzaba'),48)
nodes=inspect('undo just the corrected word')
verify('ktury rzaba')
touch(row(nodes,'ktury rzaba'),48)
nodes=inspect('redo')
verify('który rzaba')
touch(row(nodes,'który rzaba'),48)
nodes=inspect('choose')
verify('ktury rzaba')
hold(row(nodes,'ktury rzaba'),48)
nodes=inspect('lower row')
assert row(nodes,'która') is not None
touch(row(nodes,'którą'))
time.sleep(1)
verify('którą rzaba')
undo_edit('ktury rzaba')
nodes=inspect('typing')
hold(row(nodes,'ktury rzaba'),48)
nodes=inspect('type key')
assert any('✓ który' in n.get('text','') for n in nodes)
touch(next(n for n in nodes if n.get('content-desc')=='k'))
time.sleep(1)
verify('k rzaba')
undo_edit('ktury rzaba')
# Both previous undo edits restore the original caret.
select_five('LEFT')
tap_mark()
after = field().get('text')
print('STRIP after first edit',after)
assert 'ktury żaba' in after,after
# Exercise touch selection too. The launcher field is left-aligned with
# a 16 dp inset. Aim inside the first word, away from the separator.
x,y,X,Y = map(int,re.findall(r'\d+',field().get('bounds')))
shell('input','swipe',x+58,(y+Y)//2,x+58,(y+Y)//2,760)
time.sleep(1)
print('STRIP long press first word',[(s.strip())[:210] for s in shell('dumpsys','input_method').decode(errors='replace').splitlines() if 'SelStart' in s or 'SelEnd' in s or 'mSelection' in s][-6:])
tap_mark()
after = field().get('text')
print('STRIP after second edit',after)
assert 'który żaba' in after,after
shell('input','keycombination','-t','80','KEYCODE_CTRL_LEFT','KEYCODE_A')
time.sleep(0.5)
shell('input','text','za%skilka')
nodes=inspect('next word')
verify('za kilka')
hold(row(nodes,'za kilka'),46)
nodes=inspect('hold unmarked word')
assert any('✓ za' in n.get('text','') for n in nodes)
touch(row(nodes,'×'))
nodes=inspect('cancel unmarked word')
verify('za kilka')
target=row(nodes,'⟨ minut ⟩')
touch(target,166)
time.sleep(1)
verify('za kilka minut')
shell('input','keycombination','-t','80','KEYCODE_CTRL_LEFT','KEYCODE_A')
time.sleep(.6)
shell('input','text','ktury%srzaba')
nodes=inspect('gesture')
if field().get('text')=='który rzaba':
    touch(row(nodes,'który rzaba'),48)
    nodes=inspect('rejected before gesture')
verify('ktury rzaba')
# A replacement of selected text can be suggestion-only. Match the first
# word in the keyboard preview with or without an inline arrow.
target=next(n for n in nodes if n.get('class')=='android.widget.TextView' and
            n.get('package')=='tribixbite.cleverkeys.debug' and
            n.get('text','').startswith(('ktury → który rzaba','ktury rzaba')))
hold(target,48)
nodes=inspect('swipe target')
assert any('✓ który' in n.get('text','') for n in nodes)
def key(ch):
    a,b,c,d=bounds(next(n for n in nodes if n.get('content-desc','').lower()==ch))
    return ((a+c)//2,(b+d)//2)
# One continuous Android stream. P-O-T lies on the top row, so no
# independently timed shell events are necessary for the bend.
p,t=map(key,'pt')
print('PL60 gesture P-O-T',p,t)
# Cold emulator frames can starve adb input on the first traversal.
# Retry only when both the text and the selected target are unchanged.
for duration in (650,480,520):
    shell('input','touchscreen','swipe',*p,*t,duration)
    time.sleep(2)
    logs=shell('logcat','-t','1500','-d').decode(errors='replace').splitlines()
    points=[l.split('collecting point ')[-1].split(' for')[0] for l in logs if 'collecting point' in l]
    print('PL60 final points',points[-4:])
    nodes=inspect('gesture result')
    result=field().get('text')
    print('PL60 swipe output',duration,result)
    if result=='pot rzaba': break
    print('PL60 diagnostics',[l[-220:] for l in logs if re.search('Swipe|Geometric|Gesture|InputCoordinator|Keyboard2View|Pointers|CTC|Exception',l)][-35:])
    assert result=='ktury rzaba' and any('✓ który' in n.get('text','') for n in nodes)
verify('pot rzaba')
# Start from an empty, observed editor before each new draft.
def clear_draft():
    shell('input','keycombination','-t','80','KEYCODE_CTRL_LEFT','KEYCODE_A')
    time.sleep(.5)
    shell('input','keyevent','KEYCODE_DEL')
    time.sleep(1)
clear_draft()
shell('input','text','ktury%srzaba.')
nodes=inspect('two confirmed words')
verify('który żaba.')
shell('input','text','%sdalej.')
nodes=inspect('later text')
verify('który żaba. dalej.')
touch(row(nodes,'który żaba.'),48)
nodes=inspect('only first word reverted')
verify('ktury żaba. dalej.')
shell('input','text','%skot.')
nodes=inspect('no repeated correction')
verify('ktury żaba. dalej. kot.')
touch(row(nodes,'ktury żaba.'),48)
time.sleep(1)
verify('który żaba. dalej. kot.')
clear_draft()
# Measure a real text prefix to locate the thinly padded comma at this density.
shell('input','text','nie%swiem.')
nodes=inspect('measure prefix')
a,b,c,d=bounds(row(nodes,'nie wiem.'))
dx=c-a-15
clear_draft()
shell('input','text','nie%swiem%skiedy%swracasz.')
nodes=inspect('comma auto')
verify('nie wiem, kiedy wracasz.')
shell('input','text','%skot.')
nodes=inspect('comma after continuation')
touch(row(nodes,'nie wiem'),dx)
nodes=inspect('undo inserted comma')
verify('nie wiem kiedy wracasz. kot.')
touch(row(nodes,'nie wiem'),dx)
time.sleep(1)
verify('nie wiem, kiedy wracasz. kot.')
# Real private spelling service with context enabled. Verify both readings of ze.
clear_draft()
shell('input','text','wiem%sze%swracasz.')
nodes=inspect('reporting clause')
verify('wiem, że wracasz.')
# Reuse the real letter ż from the correction. ADB input text only sends ASCII.
# Compose may coalesce rapid DPAD events before the caret update arrives.
shell('input','keyevent','KEYCODE_MOVE_HOME')
time.sleep(.4)
for _ in range(4):
    shell('input','keyevent','KEYCODE_DPAD_RIGHT')
    time.sleep(.25)
shell('input','text','%stylko')
time.sleep(.5)
shell('input','keyevent','KEYCODE_MOVE_END')
nodes=inspect('restrictive particle before an existing comma')
verify('wiem tylko, że wracasz.')
preview=row(nodes,'wiem').get('text','').replace('\u2009','').split('⟨')[0].strip()
assert preview == 'wiem tylko, że wracasz.',preview
assert any('AI ✓' in n.get('text','') for n in nodes)
print('CK68 verified restrictive particle and clean preview')
# Reuse the two Polish letters produced by the service in the temporary
# emulator. Pause at the conjunction, before feeding the predicate.
shell('input','keyevent','KEYCODE_MOVE_HOME')
time.sleep(.4)
for _ in range(len('wiem tylko, ')):
    shell('input','keyevent','KEYCODE_DPAD_RIGHT')
    time.sleep(.25)
for _ in range(2):
    shell('input','keycombination','-t','80','KEYCODE_SHIFT_LEFT','KEYCODE_DPAD_RIGHT')
    time.sleep(.35)
shell('input','keycombination','-t','80','KEYCODE_CTRL_LEFT','KEYCODE_C')
time.sleep(.6)
clear_draft()
shell('input','text','pojedziemy%spod%swarunkiem%s')
time.sleep(.6)
shell('input','keycombination','-t','80','KEYCODE_CTRL_LEFT','KEYCODE_V')
time.sleep(.6)
shell('input','keyevent','KEYCODE_SPACE')
nodes=inspect('pause before the predicate')
fragment=field().get('text','').rstrip()
print('CK6101 paused',repr(fragment))
assert fragment in ('pojedziemy pod warunkiem że','pojedziemy, pod warunkiem że'),fragment
shell('input','text','jest%sczas.')
nodes=inspect('finished condition')
expected='pojedziemy, pod warunkiem że jest czas.'
actual=field().get('text','')
preview=row(nodes,'pojedziemy').get('text','').replace('\u2009','').split('⟨')[0].strip()
print('CK6101 after clipboard',repr(actual),repr(preview))
assert actual in (expected,expected.replace(',','')) and preview == expected,(actual,preview)
# A paste in Compose may restart the input connection and make the prefix
# pre-existing text. Seed only the non-ASCII token, then type the whole
# prefix in the current editor session. Require actual automatic insertion.
clear_draft()
shell('input','keycombination','-t','80','KEYCODE_CTRL_LEFT','KEYCODE_V')
time.sleep(.8)
verify('że')
shell('input','keyevent','KEYCODE_MOVE_HOME')
time.sleep(.5)
shell('input','text','pojedziemy%spod%swarunkiem%s')
time.sleep(.6)
shell('input','keyevent','KEYCODE_MOVE_END')
time.sleep(.4)
shell('input','keyevent','KEYCODE_SPACE')
nodes=inspect('pause after typing prefix')
verify('pojedziemy, pod warunkiem że ')
shell('input','text','jest%s')
nodes=inspect('condition word by word')
verify('pojedziemy, pod warunkiem że jest ')
shell('input','text','czas.')
nodes=inspect('finished typed condition')
verify(expected)
print('CK6101 verified full condition')
clear_draft()
shell('input','text','wracam%sze%ssklepu.')
nodes=inspect('preposition control')
verify('wracam ze sklepu.')
# No timing threshold may insert or suggest an ending on an open sentence.
for text in ('to jest dobry kot', 'mamy bardzo dobry wynik ', 'czy on jest w domu'):
    clear_draft()
    shell('input','text',text.replace(' ','%s'))
    time.sleep(5.8)
    nodes=inspect('open sentence')
    verify(text)
    preview=row(nodes,text.strip()).get('text').split('⟨')[0]
    assert '.' not in preview and '?' not in preview,preview
# Check the actual mark, keep the editor unchanged, then accept the hint.
shell('input','text','.')
nodes=inspect('check typed period')
verify('czy on jest w domu.')
proposal=row(nodes,'. → ?')
a,b,c,d=bounds(proposal)
touch(proposal,c-a-55)
time.sleep(1)
verify('czy on jest w domu?')
undo_edit('czy on jest w domu.')
# Reverse direction on an indirect question. The question mark is protected
# until the suggestion is touched, even when automatic commas are enabled.
clear_draft()
shell('input','text','nie%swiem,%skiedy%swracasz?')
nodes=inspect('check typed question mark')
verify('nie wiem, kiedy wracasz?')
proposal=row(nodes,'? → .')
a,b,c,d=bounds(proposal)
touch(proposal,c-a-55)
time.sleep(1)
verify('nie wiem, kiedy wracasz.')
clear_draft()
shell('input','text','nie%swiek,%skiedy%swracasz.')
nodes=inspect('known word in an indirect question')
verify('nie wiem, kiedy wracasz.')
touch(row(nodes,'nie wiem'),dx*2//3)
nodes=inspect('undo just the known word')
verify('nie wiek, kiedy wracasz.')
clear_draft()
shell('input','text','nie%swiek,%sale%stalent.')
nodes=inspect('literal noun')
verify('nie wiek, ale talent.')
logs=shell('logcat','-d','-s','CleverKeysPL:I').decode(errors='replace')
assert 'Dewpoint INT8 ready' in logs, 'No successful Android model inference'
print('CK66 verified native mmBERT inference')
clear_draft()
shell('input','text',r'to%spodobno%s\(\?\)')
nodes=inspect('parenthetical doubt')
verify('to podobno (?)')
touch(next(n for n in nodes if n.get('content-desc')=='Space'))
nodes=inspect('space after inline question mark')
touch(next(n for n in nodes if n.get('content-desc','').lower()=='a'))
nodes=inspect('first key after inline question mark')
verify('to podobno (?) a')
clear_draft()
shell('input','text','rzaba')
nodes=inspect('uncommitted word and its proposed spelling')
verify('rzaba')
touch(row(nodes,'rzaba → żaba'),48)
nodes=inspect('one tap applies an open spelling suggestion')
verify('żaba')
clear_draft()
shell('input','text',r'lista%s\(itp\)')
nodes=inspect('list abbreviation before closing parenthesis')
verify('lista (itp.)')
clear_draft()
shell('input','text','wszystko%sco%smam.%sto%sjest%skot.')
nodes=inspect('first sentence in a multi-sentence field')
verify('wszystko, co mam. to jest kot.')
clear_draft()
shell('input','text','to%sjest%skot.')
time.sleep(2)
nodes=inspect('clean automatic review')
verify('to jest kot.')
assert any('AI ✓' in n.get('text','') for n in nodes)
print('CK67 verified clean result')
clear_draft()
shell('input','text','pada%sdeszcz%sale%sjest%sdobrze.')
nodes=inspect('adversative conjunction')
verify('pada deszcz, ale jest dobrze.')
clear_draft()
shell('input','text','kawa%sczy%sherbata?')
nodes=inspect('alternative without a comma')
verify('kawa czy herbata?')
print('CK68 verified comma and protected alternative')
# Use ASCII input to avoid substitutions before the punctuation pass.
for raw,expected in [
    ('ciekawe czy jutro przyjedzie.', 'ciekawe, czy jutro przyjedzie.'),
    ('nie wiem z kim rozmawiasz.', 'nie wiem, z kim rozmawiasz.'),
    ('ciekawe czy nudne filmy?', 'ciekawe czy nudne filmy?'),
    ('nie wiem kiedy.', 'nie wiem kiedy.'),
    ('wiem od kiedy pracuje.', 'wiem, od kiedy pracuje.'),
    ('od kiedy pracuje?', 'od kiedy pracuje?'),
    ('zrobi to tak jak wczoraj.', 'zrobi to tak jak wczoraj.'),
    ('witam panie Kamilu.', 'witam, panie Kamilu.'),
    ('widzi dwie panie.', 'widzi dwie panie.'),
    ('nie mam cukru.', 'nie mam cukru.'),
    ('to jest nowy budynek mieszkalny.', 'to jest nowy budynek mieszkalny.'),
    ('pojedziemy o ile jest czas.', 'pojedziemy, o ile jest czas.'),
]:
    clear_draft()
    shell('input','text',raw.replace(' ','%s'))
    nodes=inspect('predicate and question boundary')
    verify(expected)
    print('CK69 Android verified',expected)
# Confirm both a displaced phrase and an inflected word survive the
# Binder round trip. A preview must not modify the editor on its own.
for raw,expected in [('do Warszawa.', 'Warszawy'), ('masa 5kg.', '5 kg'),
                     ('Jedziemy do warszawa.', 'Warszawy'), ('Masa 2,5kg.', '2,5 kg')]:
    clear_draft()
    shell('input','text',raw.replace(' ','%s'))
    nodes=inspect('contextual review v6.15')
    verify(raw)
    candidate=row(nodes,expected)
    print('CK615 Android proposal',candidate.get('text'),flush=True)
    assert '→ '+expected in candidate.get('text')
    if raw=='masa 5kg.':
        touch(candidate)
        time.sleep(1)
        verify('masa 5 kg.')
        undo_edit(raw)
# Check the live preview, including re-analysis after the next word.
for start,tail,plural in [('Dzieci bawi','mama.','bawią'),('Dzieci bawi','klaun.','bawią'),
                          ('Psy goni','kot.','gonią'),('Psy goni','kota.','gonią')]:
    clear_draft()
    shell('input','text',start.replace(' ','%s')+'%s')
    time.sleep(2)
    shell('input','text',tail)
    nodes=inspect('postposed subject')
    verify(start+' '+tail)
    preview=row(nodes,start.split()[0]).get('text','')
    assert tail in preview and (('→ '+plural in preview)==(tail=='kota.')),preview
    print('CK616 Android',preview,flush=True)
# Two linked adjective edits survive Binder and stay opt-in.
clear_draft()
raw='Moja dobra dom stoi.'
shell('input','text',raw.replace(' ','%s'))
nodes=inspect('agreement group')
verify(raw)
touch(next(n for n in nodes if 'AI' in n.get('text','') and '2' in n.get('text','')
           and n.get('package')=='tribixbite.cleverkeys.debug'))
nodes=inspect('group unchecked')
assert any(n.get('text')=='Apply 0 of 2' for n in nodes)
touch(next(n for n in nodes if '0/2' in n.get('text','') and 'Mój dobry' in n.get('text','')))
nodes=inspect('group selected')
assert any(n.get('text')=='Apply 2 of 2' for n in nodes)
touch(next(n for n in nodes if n.get('class')=='android.widget.CheckBox' and '→' in n.get('text','')))
nodes=inspect('individual override')
assert any(n.get('text')=='Apply 1 of 2' for n in nodes)
touch(next(n for n in nodes if n.get('text')=='Dismiss'))
verify(raw)
print('CK617 Android group and individual selection OK',flush=True)
# Test the actual IME label and character after a manual Shift override.
clear_draft()
nodes=inspect('empty editor before Shift')
def check_case(nodes,upper):
    letter=next(n for n in nodes if n.get('content-desc','').lower()=='a')
    shift=next(n for n in nodes if n.get('content-desc')=='Shift')
    assert letter.get('content-desc')==('A' if upper else 'a')
    assert shift.get('checked')==str(upper).lower()
    return letter,shift
letter,shift=check_case(nodes,True)
touch(shift)
nodes=inspect('manual lowercase in empty editor')
letter,shift=check_case(nodes,False)
touch(letter)
time.sleep(1)
verify('a')
print('CK615 empty field and manual Shift OK',flush=True)
# Manual punctuation still enables Shift on the next key.
clear_draft()
# Inject the draft, then tap Space through the IME. ADB input text bypasses
# Autocapitalisation.typed(), including its trigger for a trailing space.
shell('input','text','mamy%sbardzo%sdobry%swynik.')
nodes=inspect('draft ending in a period')
verify('mamy bardzo dobry wynik.')
touch(next(n for n in nodes if n.get('content-desc')=='Space'))
nodes=inspect('user space after period')
verify('mamy bardzo dobry wynik. ')
touch(next(n for n in nodes if n.get('content-desc','').lower()=='a'))
nodes=inspect('first key after period')
verify('mamy bardzo dobry wynik. A')
# Compare the live Shift state, letter labels and typed character after Enter.
clear_draft()
shell('input','text','mamy%sbardzo%sdobry%swynik.')
nodes=inspect('before newline')
touch(next(n for n in nodes if n.get('content-desc')=='Enter'))
nodes=inspect('period followed by Enter')
letter=next(n for n in nodes if n.get('content-desc','').lower()=='a')
shift=next(n for n in nodes if n.get('content-desc')=='Shift')
print('CK68 Enter shift',shift.get('checked'),'label',letter.get('content-desc'))
touch(letter)
time.sleep(1)
entered=field().get('text')
print('CK68 Enter typed',repr(entered))
assert entered == 'mamy bardzo dobry wynik.\nA',entered
assert letter.get('content-desc')=='A'
# With a preceding space the Shift latch may already be active before Enter.
clear_draft()
shell('input','text','mamy%sbardzo%sdobry%swynik.')
nodes=inspect('before separator')
touch(next(n for n in nodes if n.get('content-desc')=='Space'))
nodes=inspect('space before newline')
assert next(n for n in nodes if n.get('content-desc')=='Shift').get('checked')=='true'
touch(next(n for n in nodes if n.get('content-desc')=='Enter'))
nodes=inspect('Enter with Shift latched')
letter=next(n for n in nodes if n.get('content-desc','').lower()=='a')
shift=next(n for n in nodes if n.get('content-desc')=='Shift')
print('CK681 Enter shift',shift.get('checked'),'label',letter.get('content-desc'))
touch(letter)
time.sleep(1)
entered=field().get('text')
print('CK681 Enter typed',repr(entered))
assert entered in ('mamy bardzo dobry wynik. \nA','mamy bardzo dobry wynik.\nA'),entered
assert letter.get('content-desc')=='A' and shift.get('checked')=='true'
# Two independent preview-only marks. A single tap on the count must open both.
clear_draft()
pair='czy on jest w domu. czy on jest w domu.'
shell('input','text',pair.replace(' ','%s'))
nodes=inspect('two unchecked question marks')
verify(pair)
count=next(n for n in nodes if 'AI' in n.get('text','') and '2' in n.get('text','')
           and n.get('package')=='tribixbite.cleverkeys.debug')
touch(count)
nodes=inspect('both sentences in one panel')
boxes=[n for n in nodes if n.get('class')=='android.widget.CheckBox' and '→' in n.get('text','')]
print('CK681 panel',count.get('text'),[n.get('text') for n in boxes])
# --windows may repeat an accessibility subtree. Require two different
# physical rows and both distinct contexts, plus the panel's own selection count.
assert len({n.get('bounds') for n in boxes})==2
assert len({n.get('text') for n in boxes})==2
assert all(n.get('checked')=='false' for n in boxes)
assert any(n.get('text')=='Apply 0 of 2' for n in nodes)
touch(next(n for n in nodes if n.get('text')=='Dismiss'))
nodes=inspect('after the count panel')
verify(pair)
# Two physical paths to the same final key on this emulator's layout.
clear_draft()
shell('input','text','teraz%s')
nodes=inspect('before N to A')
n,a=map(key,'na')
shell('input','touchscreen','swipe',*n,*a,400)
nodes=inspect('N to A on a small Polish dictionary')
def displayed(nodes):
    return {n.get('text','').strip().lower() for n in nodes
            if n.get('package')=='tribixbite.cleverkeys.debug' and n.get('text','').strip()}
print('CK692 N-A',repr(field().get('text')),displayed(nodes))
assert 'na' in displayed(nodes) or field().get('text','').strip()=='teraz na'
clear_draft()
shell('input','text','nie%swiem%skto%s')
nodes=inspect('before M to A')
m,a=map(key,'ma')
shell('input','touchscreen','swipe',*m,*a,410)
nodes=inspect('after M to A with earlier review')
print('CK692 M-A',repr(field().get('text')),displayed(nodes))
assert field().get('text','').rstrip()=='nie wiem, kto ma'
assert 'ma' in displayed(nodes)
# Check replacement, even though the alternative is intentionally ungrammatical.
alternative=next(n for n in nodes if n.get('text','').strip() in ('mą','na') and
                 n.get('package')=='tribixbite.cleverkeys.debug')
touch(alternative)
time.sleep(1)
result=field().get('text','').rstrip()
print('CK692 replacement',repr(result))
assert result == 'nie wiem, kto '+alternative.get('text','').strip()
nodes=inspect('replacement retained comma')
# These are measurements of the whole keyboard, distinct from the unit
# tests that deliberately place the wrong form first before re-ranking.
# Exercise Polish L-stroke on the plain Latin layout as well as C-acute.
forms = ('podał','padał','podać','padać','przyjdę','przyjadę','pisał','pisać','pisania','podanie','rękę','tekę')
unavailable=[]
automatic=[]
for target,style in ([(word,'plain') for word in forms] +
                     [(word,mode) for mode in ('turn','loop') for word in ('pisania','podanie')]):
    clear_draft()
    prefix={'pisania':'wracam do ', 'podanie':'to jest moje '}.get(target,'teraz ')
    shell('input','text',prefix.replace(' ','%s'))
    nodes=inspect('before '+target)
    coords=[key(letter) for letter in target.translate(str.maketrans('łćę','lce'))]
    if style!='plain':
        # Use the same keys in the same editor. Local excursions are
        # proportional to the actual keyboard width on this emulator.
        import math
        unit=abs(key('o')[0]-key('i')[0])
        modified=[]
        for i,(cx,cy) in enumerate(coords):
            if i not in (1,2):
                modified.append((cx,cy))
            elif style=='turn':
                r=round(unit*.35)
                modified.extend([(cx+r,cy),(cx,cy+r),(cx-r,cy)])
            else:
                r=round(unit*.24)
                modified.extend((round(cx+r*math.cos(j*math.pi/4)),round(cy+r*math.sin(j*math.pi/4))) for j in range(9))
        coords=modified
    # The standard Android shell tool targets the displayed keyboard.
    # Run one command list so there is no ADB round trip between points.
    commands=[]
    def motion(action, point):
        commands.append('cmd input touchscreen motionevent %s %d %d' % (action,*point))
    motion('DOWN',coords[0])
    for (x,y),(u,v) in zip(coords,coords[1:]):
        steps=max(2,round(((u-x)**2+(v-y)**2)**.5/55))
        for j in range(1,steps+1):
            motion('MOVE',(round(x+(u-x)*j/steps),round(y+(v-y)*j/steps)))
    motion('UP',coords[-1])
    shell(' && '.join(commands))
    nodes=inspect('polyline '+style+' '+target)
    actual=field().get('text','').strip()
    visible=sorted((set(forms) | {'panie','panią','podania','pisanie'}) & displayed(nodes))
    # Read the physical order, independent of duplicated accessibility
    # subtrees. Exercise the same availability assertion on curved strokes.
    chips=sorted({(bounds(n)[0],n.get('text','').strip()) for n in nodes
                  if n.get('package')=='tribixbite.cleverkeys.debug' and
                  n.get('text','').strip() in visible})
    print('CK613.1 stroke',style,target,'committed',repr(actual),'chips',chips,flush=True)
    if actual==prefix+target:
        automatic.append(style)
    if not actual.startswith(prefix) or len(actual)<=len(prefix) or not (target in visible or actual==prefix+target):
        unavailable.append((style,target,actual,visible))
    # A subsequent word settles the previous gesture. Use the actual
    # keyboard, without exporting any text or coordinates from a phone.
    if style!='plain' or target in ('pisania','podanie','podał','przyjadę'):
        start,end=key('m'),key('a')
        shell('input','touchscreen','swipe',*start,*end,400)
        time.sleep(1.4)
print('CK613.1 automatic by style', {k:automatic.count(k) for k in ('plain','turn','loop')},flush=True)
assert not unavailable,unavailable
# Settle observations by continuing in the same regular Polish editor.
clear_draft()
shell('input','text','teraz%s')
nodes=inspect('before continuous swipes')
for letter in 'nmnm':
    start,end=key(letter),key('a')
    shell('input','touchscreen','swipe',*start,*end,400)
    time.sleep(1.3)
nodes=inspect('after continuous swipes')
print('CK6132 sample',field().get('text',''),flush=True)
# Check how the default Ctrl south-west action maps on this emulator.
a,b,c,d=bounds(next(n for n in nodes if n.get('content-desc')=='Control'))
shell('input','swipe',(a+2*c)//3,(2*b+d)//3,a+12,d-12,145)
nodes=inspect('clipboard probe')
print('PL60 clipboard probe preview visible',any(n.get('content-desc')=='Expand text preview' for n in nodes))
# The debug emulator has only the synthetic fixtures above.
shell('am','start','-W','-n','tribixbite.cleverkeys.debug/tribixbite.cleverkeys.SettingsActivity')
time.sleep(2)
def screen():
    shell('uiautomator','dump','/sdcard/gestureprofile.xml')
    return list(ET.fromstring(adb('exec-out','cat','/sdcard/gestureprofile.xml')).iter('node'))
def find_button(label):
    for attempt in range(16):
        items=screen()
        for item in items:
            if label.lower() in item.get('text','').lower():
                x,y,X,Y=bounds(item)
                if Y-y>10 and X>x:
                    return item
        shell('input','swipe',650,1560,650,790,540)
        time.sleep(.65)
    raise AssertionError((label,[i.get('text','')[:50] for i in items if i.get('text')]))
touch(find_button('Privacy & Data'))
time.sleep(1.1)
for trial in range(2):
    touch(find_button('Refresh results'))
    time.sleep(.8)
    dialog=screen()
    result=' '.join(i.get('text','') for i in dialog)
    print('CK6132 refresh',trial,result[:1800],flush=True)
    assert 'Refreshed at' in result and 'No new gestures' in result
    assert 'Copy statistics' in result and 'Observation is on' in result
    count=int(re.search(r'Gestures (\d+)',result).group(1))
    assert count>0
    motion=int(re.search(r'Gestures with interior measurements\s*·\s*(\d+)',result).group(1))
    print('CK614 profile',motion,flush=True)
    for title in ('Interior key offsets','Bends','Loop size and shape','Speed and changes of pace'):
        assert title in result,title
    assert motion>0
    if trial==0:
        firstMotion=motion
        first=count
    else:
        assert count==first and motion==firstMotion
        touch(next(i for i in dialog if i.get('text')=='Copy statistics'))
        time.sleep(1)
        dialog=screen()
        assert any(i.get('text')=='Copied' for i in dialog)
        print('CK6132 copy confirmed',flush=True)
    touch(next(i for i in dialog if i.get('text')=='Close'))
    time.sleep(.6)
print('CK6132 checked stable nonzero count',first,flush=True)
PY
