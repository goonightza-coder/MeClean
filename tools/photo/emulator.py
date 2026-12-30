"""Runs the real app on an emulator with an album of edited copies and look-alikes and compares what the
scan finds with the truth. python emulator.py <set of build.py> <apk> <out> <apk before>"""
import collections, glob, json, os, random, re, subprocess, sys, time
import numpy as np
from PIL import Image, ImageDraw
sys.path.insert(0, os.path.dirname(__file__)); import edits
D, apk, out, before = sys.argv[1:5]
A = "/tmp/album"; os.makedirs(out, exist_ok=True); os.makedirs(A + "/Photos", exist_ok=True); os.makedirs(A + "/Screenshots", exist_ok=True)
def sh(c, t=120): return subprocess.run(c, shell=True, capture_output=True, text=True, timeout=t).stdout
R = [l.split("\t") for l in open(D + "/list.tsv").read().split("\n")]
op = lambda r: Image.open(f"{D}/img/{r[0]}").convert("RGB")
truth = {}   # file name -> photo it was made from
def put(im, name, g, q=92, folder="Photos"): im.save(f"{A}/{folder}/{name}.jpg", quality=q); truth[name + ".jpg"] = g; when = time.time() - (90000 if "original" in name or name.endswith("_slip") else 3600); os.utime(f"{A}/{folder}/{name}.jpg", (when, when))
cd = [r for r in R if r[1] == "copydays" and r[4] == ""]; coco = [r for r in R if r[1] == "coco" and r[4] == ""]
kinds = [edits.warm, edits.bw, edits.dark, edits.crop50, edits.caption, edits.screenshot, edits.combo, edits.frame, edits.mirror, edits.story]
for k, r in enumerate(cd[:30]):
    im = op(r); im = im.resize((im.width * 2, im.height * 2), Image.BICUBIC); put(im, f"A{k:02d}_original", f"A{k}")
    for j in range(3): e = kinds[(k * 3 + j) % len(kinds)]; put(edits.make(im, e, k), f"A{k:02d}_{e.__name__}", f"A{k}", folder="Screenshots" if e is edits.screenshot else "Photos")
for k, r in enumerate(coco[:150]): put(op(r), f"B{k:03d}", f"B{k}")
hol = collections.defaultdict(list); [hol[r[3]].append(r) for r in R if r[1] == "holidays" and r[4] == ""]
for k, (sc, l) in enumerate(list(hol.items())[:40]):
    for j, r in enumerate(l[:3]): put(op(r), f"C{k:02d}_{j}", f"C{k}_{j}")
def slip(amount, seed):
    r = random.Random(seed); im = Image.new("RGB", (1080, 1600), (245, 248, 252)); d = ImageDraw.Draw(im); d.rectangle((0, 0, 1080, 220), fill=(20, 90, 160)); d.text((60, 80), "MyBank  Transfer OK", font=edits.font(54), fill="white")
    for i, (a, b) in enumerate((("Date", f"{r.randint(1, 28)} Dec 2026 {r.randint(0, 23)}:{r.randint(10, 59)}"), ("From", "SOMCHAI J  xxx-1234"), ("To", f"KANYA P xxx-{r.randint(1000, 9999)}"), ("Amount", f"{amount:,}.00 THB"), ("Ref", str(r.randint(10**14, 10**15))))):
        d.text((60, 280 + i * 110), a, font=edits.font(38), fill=(120, 130, 140)); d.text((330, 280 + i * 110), b, font=edits.font(40), fill=(20, 30, 40))
    q = np.random.default_rng(seed).integers(0, 2, (29, 29)) * 255; im.paste(Image.fromarray(q.astype("uint8")).resize((420, 420), 0).convert("RGB"), (330, 1050)); return im
for k in range(6):
    put(slip(1250 + k, k), f"S{k}_slip", f"S{k}"); put(slip(1750 + k, k), f"S{k}_other_amount", f"S{k}x"); put(edits.jpeg(slip(1250 + k, k), 60), f"S{k}_saved_again", f"S{k}", 80)
# a collage of two photos, and a group of two shots with a bigger edited copy of one of them
w = Image.new("RGB", (2400, 900)); w.paste(op(coco[0]).resize((1200, 900)), (0, 0)); w.paste(op(coco[1]).resize((1200, 900)), (1200, 0)); put(w, "K0_collage", "K0")
# odd files
Image.new("RGB", (40, 3000), (200, 10, 10)).save(A + "/Photos/odd_thin.png"); Image.new("RGBA", (600, 600), (0, 0, 0, 0)).save(A + "/Photos/odd_clear.png")
Image.fromarray(np.random.default_rng(1).integers(0, 255, (35, 5000, 3), np.uint8)).save(A + "/Photos/odd_wide.png"); open(A + "/Photos/odd_broken.jpg", "wb").write(open(A + "/Photos/B000.jpg", "rb").read()[:9000])
Image.new("RGB", (900, 900), (255, 255, 255)).save(A + "/Photos/odd_white.jpg"); op(cd[40]).resize((6000, 4500)).save(A + "/Photos/odd_big.jpg", quality=95)
print("album", len(truth), "photos")
print(sh("adb root"), sh("adb wait-for-device; adb shell mkdir -p /sdcard/Pictures; adb push /tmp/album/. /sdcard/Pictures/ | tail -1", 400))
sh("adb shell content call --method scan_volume --uri content://media --arg external_primary"); time.sleep(6)
print(sh(f"adb install -r -g {before}", 300)); sh("adb logcat -c"); sh("adb shell settings put global hide_error_dialogs 1")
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
MAIN = "adb shell am start -W -n com.meclean.app/.MainActivity"
def scan(tagname, most=900):
    sh("adb shell am force-stop com.meclean.app"); sh(MAIN); time.sleep(5); show("home " + tagname); t0 = time.time(); peak = 0; steps = {}
    if not tap("^สแกน 1 หมวด", 2) and not tap("^สแกน ", 2): return
    while time.time() - t0 < most:
        t = " ".join(a for a, _ in texts()); m = re.search(r"TOTAL PSS:\s+(\d+)", sh("adb shell dumpsys meminfo com.meclean.app")); peak = max(peak, int(m[1]) if m else 0)
        steps.setdefault(t[:160], round(time.time() - t0))
        if "กำลังสแกน" not in t and "หยุดชั่วคราว" not in t: break
        time.sleep(1)
    print(f"### {tagname}: scan {time.time() - t0:.0f} s, most memory {peak // 1024} MB"); print(list(steps.items())[:12]); time.sleep(3); show("results " + tagname); judge(tagname)
def judge(tagname):
    sh("rm -f /tmp/r.json; adb pull /data/data/com.meclean.app/files/last_result.json /tmp/r.json")
    if not os.path.exists("/tmp/r.json"): return print("!! no result file")
    G = [g for g in json.load(open("/tmp/r.json"))["groups"] if g["cat"] == "IMAGE"]; print("groups", collections.Counter(g["kind"] for g in G))
    ids = [i["id"] for g in G for i in g["items"]]; print("picture in two groups:", len(ids) - len(set(ids)), " same group id:", len(G) - len({g["id"] for g in G}), " without exactly one kept:", sum(1 for g in G if g["kind"] != "BLURRY" and sum(i["k"] for i in g["items"]) != 1))
    of = {}; [of.setdefault(i["n"], n) for n, g in enumerate(G) if g["kind"] != "BLURRY" for i in g["items"]]
    A_ = [f for f in truth if f[0] == "A" and "original" not in f]; miss = [f for f in A_ if of.get(f, -1) != of.get(f[:3] + "_original.jpg", -2)]
    print(f"edited copies with their original: {len(A_) - len(miss)} of {len(A_)}; missing", miss)
    for g in G:
        n = [i["n"] for i in g["items"]]
        if g["kind"] != "BLURRY" and len({truth.get(x, x) for x in n}) > 1: print("   mixed", g["kind"], n)
    print("   edited groups that keep a cropped, framed or filtered one although the original is in it:", [[i["n"] for i in g["items"]] for g in G if g["kind"] == "EDITED" and any("original" in i["n"] and not i["k"] for i in g["items"])])
    print("   slips:", [(g["kind"], [i["n"] for i in g["items"]]) for g in G if g["items"][0]["n"][0] == "S" and g["kind"] != "BLURRY"])
    print("   kept in edited groups:", collections.Counter(re.sub(r"^\w\d+_?", "", i["n"]) for g in G if g["kind"] == "EDITED" for i in g["items"] if i["k"]))
scan("before")
print(sh(f"adb install -r -g {apk}", 300)); sh(MAIN); time.sleep(5); show("home after the update"); judge("old result after the update")
scan("new"); print("database version", sh("adb shell \"sqlite3 /data/data/com.meclean.app/databases/meclean_scan_cache.db 'PRAGMA user_version; SELECT COUNT(*), SUM(copy_emb IS NOT NULL), SUM(copy_failed), SUM(p_hash<>0) FROM image_cache; SELECT note & 15, COUNT(*) FROM copy_pairs GROUP BY note & 15;'\""))
tap("เลือกทั้งหมด", 3); show("what to pick"); tap("ยกเลิก", 2)
b = [b for a, b in texts() if a == "คล้ายกัน"]; b and sh(f"adb shell input tap {(b[0][0]+b[0][2])//2} {(b[0][1]+b[0][3])//2}"); time.sleep(2); show("similar only"); tap("เลือกทั้งหมด", 3); show("what to pick, similar only"); tap("^แต่งภาพ", 1); show("edited ticked"); tap("^เลือก ", 3); show("picked with a note")
tap("ตรวจสอบ", 4); show("one group")
scan("again")
# stop in the middle, then finish
sh("adb shell am force-stop com.meclean.app; adb shell rm /data/data/com.meclean.app/databases/meclean_scan_cache.db*"); sh(MAIN); time.sleep(4); tap("^สแกน 1 หมวด", 14) or tap("^สแกน ", 14); show("middle"); tap("หยุดชั่วคราว", 4); show("paused"); tap("สแกนต่อ", 3); tap("ยกเลิก", 3); show("cancelled"); time.sleep(3)
scan("after a cancelled one")
print("CRASHES:", sh("adb logcat -d -b crash | head -60") or "none"); print("ANR:", sh("adb logcat -d | grep -E 'ANR in|not responding' | head") or "none")
print(sh("adb logcat -d | grep -iE 'TfliteImageEmbedder|OutOfMemory|SQLiteException' | head -12"))
