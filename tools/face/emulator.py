"""Runs the real app on an emulator with a made-up album of LFW pictures and compares the people it
finds with the truth. python emulator.py <lfw> <apk> <out>"""
import collections, glob, os, random, re, sqlite3, subprocess, sys, time
import cv2, numpy as np
from PIL import Image

lfw, apk, out = sys.argv[1:4]
os.makedirs(out, exist_ok=True); os.makedirs("/tmp/album", exist_ok=True)
rnd = random.Random(5)
def sh(c, t=120): return subprocess.run(c, shell=True, capture_output=True, text=True, timeout=t).stdout
people = sorted(d for d in glob.glob(lfw + "/*") if len(glob.glob(d + "/*")) >= 14)
rnd.shuffle(people); people = people[:12]
single = sorted(d for d in glob.glob(lfw + "/*") if len(glob.glob(d + "/*")) == 1); rnd.shuffle(single)
def read(f, side): return cv2.resize(cv2.imread(f), (side, side), interpolation=cv2.INTER_CUBIC)
n = 0
def save(img, names, turn=False):
    global n
    n += 1; f = f"/tmp/album/IMG_{n:04d}__{'+'.join(names)}.jpg"
    im = Image.fromarray(img[:, :, ::-1])
    if turn:  # stored lying on its side with an EXIF note, as phones do
        ex = Image.Exif(); ex[0x0112] = 6
        im.rotate(90, expand=True).save(f, quality=90, exif=ex)
    else: im.save(f, quality=90)
code = {}
def tag(d): return code.setdefault(d, f"p{len(code)}")
pool = {d: sorted(glob.glob(d + "/*"))[:14] for d in people}
for d in people:
    for k, f in enumerate(pool[d][:8]): save(read(f, 900), [tag(d)], turn=k % 4 == 1)
for g in range(24):  # group photos: small faces in a big picture
    who = rnd.sample(people, 3) + [single[g]]
    c = np.full((2250, 3000, 3), (150, 120, 90), np.uint8); s = rnd.choice([340, 450, 600])
    for k, d in enumerate(who):
        f = rnd.choice(pool[d][8:]) if d in pool else glob.glob(d + "/*")[0]
        x = 60 + k * 730; y = rnd.randint(100, 2100 - s); c[y:y + s, x:x + s] = read(f, s)
    save(c, [tag(d) for d in who], turn=g % 5 == 0)
for d in single[40:100]: save(read(glob.glob(d + "/*")[0], 700), [tag(d)])
for k in range(10): save(np.random.default_rng(k).integers(0, 255, (600, 800, 3), np.uint8), ["none"])
truth = {os.path.basename(f): [t for t in re.search("__(.*)\\.jpg", f)[1].split("+") if t != "none"] for f in glob.glob("/tmp/album/*")}
print("album", len(truth), "photos", sum(map(len, truth.values())), "faces")

print(sh("adb root"), sh("adb wait-for-device; adb shell mkdir -p /sdcard/Pictures/album; adb push /tmp/album/. /sdcard/Pictures/album/ | tail -1", 300))
sh("adb shell content call --method scan_volume --uri content://media --arg external_primary"); time.sleep(5)
print(sh(f"adb install -r -g {apk}", 300)); sh("adb logcat -c")
shot = 0
def texts():
    sh("adb shell uiautomator dump /sdcard/u.xml"); x = sh("adb shell cat /sdcard/u.xml")
    return [(m[1], [int(v) for v in re.findall(r"\d+", m[2])]) for m in re.finditer(r'text="([^"]+)"[^>]*?bounds="([^"]+)"', x)]
def show(tagname):
    global shot
    shot += 1; subprocess.run(f"adb exec-out screencap -p > {out}/{shot:02d}_{tagname}.png", shell=True); t = texts()
    print(f"--- {tagname}:", " | ".join(a for a, _ in t)[:900]); return t
def tap(word, wait=2.0, hold=False):
    for _ in range(8):
        for a, b in texts():
            if word in a:
                x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
                sh(f"adb shell input swipe {x} {y} {x} {y} 900" if hold else f"adb shell input tap {x} {y}"); time.sleep(wait); return b
        time.sleep(1)
    print("!! not on screen:", word); return None
sh("adb shell am start -W -n com.meclean.app/.MainActivity"); time.sleep(4)
show("home"); tap("คนในรูป"); show("intro"); t0 = time.time(); tap("เปิดใช้", 3); show("running")
while time.time() - t0 < 900:
    t = " ".join(a for a, _ in texts())
    if "กำลัง" not in t and "ตรวจแล้ว" in t: break
    time.sleep(3)
print("search took about %.0f s" % (time.time() - t0)); time.sleep(3); show("people")

def judge(tagname):
    sh("adb shell am force-stop com.meclean.app") if tagname == "end" else None
    for e in ("", "-wal", "-shm"): sh(f"rm -f /tmp/people.db{e}; adb pull /data/data/com.meclean.app/databases/people.db{e} /tmp/people.db{e}")
    ids = {int(i): f for i, f in re.findall(r"_id=(\d+), _display_name=(\S+)", sh("adb shell content query --uri content://media/external/images/media --projection _id:_display_name"))}
    c = sqlite3.connect("/tmp/people.db")
    rows = c.execute("SELECT f.photo, f.l, f.clear, cl.person, p.number FROM face f LEFT JOIN cluster cl ON cl.id=f.cluster LEFT JOIN person p ON p.id=cl.person ORDER BY f.photo, f.l").fetchall()
    by = collections.defaultdict(list)
    for r in rows: by[r[0]].append(r)
    exact = sum(len(by.get(i, [])) == len(truth[f]) for i, f in ids.items() if f in truth)
    who = collections.defaultdict(collections.Counter); where = collections.defaultdict(collections.Counter)
    for i, f in ids.items():
        if f in truth and len(by.get(i, [])) == len(truth[f]):
            for r, name in zip(by[i], truth[f]):  # both from left to right
                if r[4]: who[r[4]][name] += 1
                where[name][r[4] or 0] += 1
    print(f"### {tagname}: {len(rows)} faces, right number of faces in {exact} of {len(truth)} photos, people shown {len(who)} (12 real)")
    for k, v in sorted(who.items()): print("   person", k, dict(v))
    print("   the 12:", {n: dict(v) for n, v in where.items() if sum(v.values()) >= 8})
    print("   apart", c.execute("SELECT COUNT(*) FROM apart").fetchone(), "questions", c.execute("SELECT a,b,score FROM question").fetchall())
judge("after the search")

t = texts(); first = [b for a, b in t if a.startswith("คนที่")]
if first:
    b = first[0]; sh(f"adb shell input tap {(b[0]+b[2])//2} {b[1]-120}"); time.sleep(4); show("person")
    tap("แก้ชื่อ"); show("rename"); sh("adb shell input text Mae"); time.sleep(1); tap("บันทึก", 4); show("renamed")
    g = tap("เดี่ยว", 3); show("alone")
    w = [b for a, b in texts() if "20" in a and a[-4:].isdigit()]
    if w:
        y = w[-1][3] + 150; sh(f"adb shell input swipe 200 {y} 200 {y} 900"); time.sleep(1.5); show("picked"); tap("ไม่ใช่คนนี้", 6); show("removed one")
    tap("รวมกับคนอื่น", 3); show("merge dialog"); sh("adb shell input keyevent 4"); time.sleep(1)
    sh("adb shell input keyevent 4"); time.sleep(3)
judge("after rename and one removal")
show("people again"); tap("อยู่ด้วยกัน"); t = show("together")
c = [b for a, b in t if a.endswith("รูป") and a.split()[0].isdigit()][:2]
for b in c: sh(f"adb shell input tap {(b[0]+b[2])//2} {b[1]-150}"); time.sleep(1)
show("two picked"); tap("ดูรูปที่อยู่ด้วยกัน", 4); show("together photos"); sh("adb shell input keyevent 4"); time.sleep(2)
tap("มีรูปมากสุด"); sh("adb shell input swipe 500 1800 500 300 300"); time.sleep(2); tap("ยังไม่แน่ใจ", 5); show("unsure"); sh("adb shell input keyevent 4"); time.sleep(2)
sh("adb shell input swipe 500 300 500 1900 300"); time.sleep(1)
if tap("ช่วยยืนยัน", 3): show("ask"); tap("ไม่ใช่ คนละคน", 3); show("ask 2"); sh("adb shell input keyevent 4"); time.sleep(2)
sh("adb shell input keyevent 4"); time.sleep(3); show("home after")
tap("ตั้งค่า", 3)
for _ in range(4): sh("adb shell input swipe 500 1800 500 300 200")
time.sleep(1); show("settings"); tap("ปิดและลบ", 2); show("wipe dialog")
bs = [b for a, b in texts() if a == "ปิดและลบ"]
if bs: b = bs[-1]; sh(f"adb shell input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}"); time.sleep(5)
show("wiped"); print("files left:", sh("adb shell ls -la /data/data/com.meclean.app/databases /data/data/com.meclean.app/files"))
print("CRASHES:", sh("adb logcat -d | grep -E 'FATAL|AndroidRuntime|com.meclean.*Exception' | head -40") or "none")
print(sh("adb logcat -d | grep -i 'tflite' | head -8"))
