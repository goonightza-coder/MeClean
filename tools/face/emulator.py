"""Runs the real app on an emulator with a made-up album of LFW pictures and compares the people it
finds with the truth. python emulator.py <lfw> <apk> <out>"""
import collections, glob, os, random, re, sqlite3, subprocess, sys, time
import cv2, numpy as np
from PIL import Image

lfw, apk, out = sys.argv[1:4]; before = sys.argv[4] if len(sys.argv) > 4 else None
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
print(sh(f"adb install -r -g {before or apk}", 300)); sh("adb logcat -c"); sh("adb shell settings put global hide_error_dialogs 1")
shot = 0
def texts():
    for _ in range(3):
        sh("adb shell uiautomator dump /sdcard/u.xml"); x = sh("adb shell cat /sdcard/u.xml")
        m = re.search(r'text="Wait"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)  # the emulator's own launcher hangs at times
        if not m: break
        print("(emulator dialog:", re.findall(r"text=\"([^\"]*responding)", x), ")"); a, b, c, d = map(int, m.groups()); sh(f"adb shell input tap {(a+c)//2} {(b+d)//2}"); time.sleep(3)
    return [(m[1], [int(v) for v in re.findall(r"\d+", m[2])]) for m in re.finditer(r'text="([^"]+)"[^>]*?bounds="([^"]+)"', x)]
def show(tagname):
    global shot
    shot += 1; subprocess.run(f"adb exec-out screencap -p > {out}/{shot:02d}_{tagname}.png", shell=True); t = texts()
    print(f"--- {tagname}:", " | ".join(a for a, _ in t)[:900]); return t
def tap(word, wait=2.0, hold=False):
    for _ in range(8):
        for a, b in texts():
            if (a.startswith(word[1:]) if word[0] == '^' else word in a):
                x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
                sh(f"adb shell input swipe {x} {y} {x} {y} 900" if hold else f"adb shell input tap {x} {y}"); time.sleep(wait); return b
        time.sleep(1)
    print("!! not on screen:", word); return None
def search():
    sh("adb shell am start -W -n com.meclean.app/.MainActivity"); time.sleep(4)
    show("home"); tap("คนในรูป"); show("intro"); t0 = time.time(); tap("เปิดใช้", 3); show("running")
    while time.time() - t0 < 300:
        t = " ".join(a for a, _ in texts())
        if "กำลัง" not in t and "ตรวจแล้ว" in t: break
        time.sleep(3)
    print("search took about %.0f s" % (time.time() - t0)); time.sleep(3); show("people")

def judge(tagname):
    sh("adb shell am force-stop com.meclean.app") if tagname == "end" else None
    for e in ("", "-wal", "-shm"): sh(f"rm -f /tmp/people.db{e}; adb pull /data/data/com.meclean.app/databases/people.db{e} /tmp/people.db{e}")
    ids = {int(i): f for i, f in re.findall(r"_id=(\d+), _display_name=(\S+)", sh("adb shell content query --uri content://media/external/images/media --projection _id:_display_name"))}
    c = sqlite3.connect("/tmp/people.db")
    rows = c.execute("SELECT f.photo, f.l, f.clear, cl.person, p.number, p.name FROM face f LEFT JOIN cluster cl ON cl.id=f.cluster LEFT JOIN person p ON p.id=cl.person ORDER BY f.photo, f.l").fetchall()
    by = collections.defaultdict(list)
    for r in rows: by[r[0]].append(r)
    exact = sum(len(by.get(i, [])) == len(truth[f]) for i, f in ids.items() if f in truth)
    who = collections.defaultdict(collections.Counter); where = collections.defaultdict(collections.Counter)
    for i, f in ids.items():
        if f in truth and len(by.get(i, [])) == len(truth[f]):
            for r, name in zip(by[i], truth[f]):  # both from left to right
                if r[4]: who[r[5] or r[4]][name] += 1
                where[name][r[4] or 0] += 1
    print(f"### {tagname}: {len(rows)} faces, right number of faces in {exact} of {len(truth)} photos, people shown {len(who)} (12 real)")
    for k, v in sorted(who.items(), key=str): print("   person", k, dict(v))
    print("   the 12:", {n: dict(v) for n, v in where.items() if sum(v.values()) >= 8})
    print("   apart", c.execute("SELECT COUNT(*) FROM apart").fetchone(), "questions", c.execute("SELECT a,b,score FROM question").fetchall())
def cell(name):  # the picture above a person's name
    for _ in range(3):
        for a, b in texts():
            if a == name: sh(f"adb shell input tap {(b[0]+b[2])//2} {b[1]-90}"); time.sleep(3); return True
        time.sleep(1)
    print("!! no person", name)
if before:  # what an update does to someone who used 1.7
    search(); judge("1.7"); cell("คนที่ 1"); tap("แก้ชื่อ"); sh("adb shell input text Mae"); time.sleep(1); tap("บันทึก", 5); judge("1.7 with a name")
    print(sh(f"adb install -r -g {apk}", 300)); sh("adb shell am start -W -n com.meclean.app/.MainActivity"); time.sleep(12); show("home after the update"); tap("คนในรูป", 5); show("people after the update"); judge("after the update")
    sh("adb shell pm clear com.meclean.app"); [sh(f"adb shell pm grant com.meclean.app android.permission.{x}") for x in ("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "POST_NOTIFICATIONS")]
search(); judge("after the search")

def bounds(tagname):
    size = sh("adb shell wm size").split()[-1]
    print(f"~~~ {tagname} on {size}:", "; ".join(f"{a[:26]}@{b}" for a, b in texts()))
def back(k=1):
    for _ in range(k): sh("adb shell input keyevent 4"); time.sleep(2)
def sql(q):  # the app must be stopped
    print(sh(f"adb shell \"sqlite3 /data/data/com.meclean.app/databases/people.db '{q}'\"").strip())
MAIN = "adb shell am start -W -n com.meclean.app/.MainActivity"
bounds("people")
if cell("คนที่ 1"):
    show("person"); bounds("person")
    friend = next((a.split("กับ ")[1].rsplit(" ", 1)[0] for a, _ in texts() if a.startswith("กับ ")), None)
    tap("แก้ชื่อ"); show("rename"); sh("adb shell input text Mae"); time.sleep(1); tap("บันทึก", 4); tap("เดี่ยว", 3)
    w = [b for a, b in texts() if "20" in a and a[-4:].isdigit()]
    if w:
        y = w[-1][3] + 150; sh(f"adb shell input swipe 200 {y} 200 {y} 900"); time.sleep(1.5); show("picked"); tap("ไม่ใช่คนนี้", 6); show("removed one")
    tap("รวมกับคนอื่น", 3); show("merge dialog"); back(2)
judge("after rename and one removal")
tap("อยู่ด้วยกัน"); cell("Mae"); cell(friend); show("two picked"); tap("^ดูรูปที่อยู่ด้วยกัน", 4); show("together photos"); back()
tap("มีรูปมากสุด"); sh("adb shell input swipe 500 1800 500 300 300"); time.sleep(2); tap("ยังไม่แน่ใจ", 6); show("unsure"); bounds("unsure")
sh("adb shell input tap 160 480"); time.sleep(3); show("who is it"); sh("adb shell input keyevent 4"); time.sleep(1); back()

# questions rarely come up with such clean pictures: put two in by hand
sh("adb shell am force-stop com.meclean.app"); time.sleep(1)
sql("INSERT INTO question SELECT MIN(a.id,b.id),MAX(a.id,b.id),0.71 FROM person a, person b WHERE a.number=2 AND b.number=3;")
sql("INSERT INTO question SELECT MIN(a.id,b.id),MAX(a.id,b.id),0.64 FROM person a, person b WHERE a.number=4 AND b.number=5;")
sql("INSERT INTO question SELECT MIN(a.id,b.id),MAX(a.id,b.id),0.60 FROM person a, person b WHERE a.number=6 AND b.number=7;")
sh(MAIN); time.sleep(5); show("home with questions"); bounds("home"); tap("คนในรูป", 3); tap("ช่วยยืนยัน", 3); show("ask"); bounds("ask")
tap("ไม่ใช่ คนละคน", 3); show("ask 2"); tap("ใช่ คนเดียวกัน", 4); show("ask 3"); tap("ข้ามไป", 4); show("ask done"); back()
judge("after answers (4 and 5 joined on purpose)")

# new photos later: only those are looked at, everything decided stays
for k, d in enumerate(people[:3]):
    for f in pool[d][8:10]: save(read(f, 800), [tag(d)])
new = sorted(glob.glob("/tmp/album/*"))[-6:]
for f in new: sh(f"adb push '{f}' /sdcard/Pictures/album/"); truth[os.path.basename(f)] = re.search("__(.*)\\.jpg", f)[1].split("+")
sh("adb shell content call --method scan_volume --uri content://media --arg external_primary"); time.sleep(5)
back(); tap("คนในรูป", 20); show("after 6 new photos"); judge("after 6 new photos")

# stop at once, before the first photo
sh("adb shell am force-stop com.meclean.app"); sql("DELETE FROM photo;"); sh(MAIN); time.sleep(5); tap("คนในรูป", 0.1)
b = [900, 520]  # where "stop" is; tapped blindly because reading the screen takes seconds
for _ in range(6): sh(f"adb shell input tap {b[0]} {b[1]}")
time.sleep(5); show("stopped at once")

# stop in the middle, start again, close the app while it runs
sh("adb shell am force-stop com.meclean.app"); sql("DELETE FROM photo;"); sh(MAIN); time.sleep(5); tap("คนในรูป", 5); show("everything again")
tap("หยุด", 0.3); show("stopped"); time.sleep(4); show("stopped 2"); tap("ยังไม่ได้ตรวจ", 3); show("going on"); sh("adb shell input keyevent 3"); time.sleep(5)
print("notification:", sh("adb shell dumpsys notification --noredact | grep -A1 -E 'android.(title|text)=' | grep -i 'รูป' | head -4"), "service:", sh("adb shell dumpsys activity services com.meclean.app | grep -c PeopleService"), "awake:", sh("adb shell dumpsys power | grep MeClean"))
time.sleep(50); print("service after the end:", sh("adb shell dumpsys activity services com.meclean.app | grep -c PeopleService"), "awake:", sh("adb shell dumpsys power | grep MeClean")); sh(MAIN); time.sleep(4); show("back again"); judge("after all of that")

back(); tap("ตั้งค่า", 3)
for _ in range(5): sh("adb shell input swipe 500 1800 500 300 200")
time.sleep(1); show("settings"); tap("ปิดและลบ", 2); show("wipe dialog")
bs = [b for a, b in texts() if a == "ปิดและลบ"]
if bs: b = bs[-1]; sh(f"adb shell input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}"); time.sleep(5)
show("wiped"); print("files left:", sh("adb shell ls -s /data/data/com.meclean.app/databases /data/data/com.meclean.app/files"))
tap("หน้าหลัก", 3); show("home wiped")
for size, dens in (("1080x2412", 480), ("1080x2412", 420), ("720x1280", 320), ("720x1600", 320)):
    sh(f"adb shell wm size {size}; adb shell wm density {dens}"); time.sleep(4); sh(MAIN); time.sleep(3); bounds(f"home density {dens}")
print("CRASHES:", sh("adb logcat -d -b crash | head -60") or "none")
print("ANR:", sh("adb logcat -d | grep -E 'ANR in|not responding' | head") or "none")
print(sh("adb logcat -d | grep -iE 'tflite|XNNPACK' | head -8"))
