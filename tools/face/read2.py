"""read2.py <set> <models> <src> <out.npz>: every face of a picture set, read by SFace, as found
and with the five points looked up again on enlarged cut-outs, also mirrored and slightly moved. For measuring only.
(AuraFace, Apache-2.0, was measured the same way: 47 % of the unclear faces named at 1 % wrong, SFace 55 %.)"""
import glob, os, re, sys, time
import numpy as np, cv2
from PIL import Image, ImageOps
from facelib import Finder, REF, similarity, norm, frontal, decode
which, models, src, out = sys.argv[1:5]
F = Finder(models)
def crop(im, pts, ref=REF):
    m = similarity(pts, ref); k = np.hypot(m[0, 0], m[1, 0]); n = 1; s = im
    while k * n < 0.5: n *= 2
    if n > 1: s = cv2.resize(im, (max(1, im.shape[1] // n), max(1, im.shape[0] // n)), interpolation=cv2.INTER_AREA); m = m.copy(); m[:, :2] *= n
    return cv2.warpAffine(s, m, (112, 112), flags=cv2.INTER_LINEAR)[:, :, ::-1]
def refine(im, f, wide=220):
    """The face alone, [wide] pixels wide in the detector's view."""
    s = wide / max(f["w"], f["h"]); v = 640 / s; x = f["x"] + f["w"] / 2 - v / 2; y = f["y"] + f["h"] / 2 - v / 2
    c = cv2.warpAffine(im, np.array([[s, 0, -x * s], [0, s, -y * s]], np.float32), (640, 640), flags=cv2.INTER_AREA if s < 1 else cv2.INTER_LINEAR)
    best = None
    for q in decode(F.yn(c), 0.4):
        cx, cy = q[1] + q[3] / 2, q[2] + q[4] / 2
        if abs(cx - 320) < wide * .35 and abs(cy - 320) < wide * .35 and wide * .55 < max(q[3], q[4]) < wide * 1.7 and (best is None or q[0] > best[0]): best = q
    return None if best is None else best[5] / s + np.array([x, y], np.float32)
JIT = [(1.04, 0, 0), (.96, 0, 0), (1, 2, 0), (1, -2, 0), (1, 0, 2), (1, 0, -2)]
rows = []
VAR = ["now", "p140", "p220", "p320", "pmean", "pmean2"]
def add(im, f, who, photo, minute, bad):
    P = {w: refine(im, f, w) for w in (140, 220, 320)}; got = [p for p in P.values() if p is not None]; base = f["pts"]
    mean = np.mean(got, 0) if got else base; both = np.mean(got + [base], 0)
    pts = [base] + [P[w] if P[w] is not None else base for w in (140, 220, 320)] + [mean, both]
    C = [crop(im, p) for p in pts]; J = [crop(im, mean, (REF - 56) * k + 56 + np.array([dx, dy], np.float32)) for k, dx, dy in JIT]
    E = np.stack([F.sf(q)[0].reshape(-1) for c in C for q in (c, c[:, ::-1])] + [F.sf(q)[0].reshape(-1) for c in J for q in (c, c[:, ::-1])]); L = np.linalg.norm(E, axis=1)
    rows.append(dict(who=who, photo=photo, minute=minute, bad=bad, clear=f["clear"], front=f["front"], front2=frontal(mean), score=f["score"], size=min(f["w"], f["h"]), seen=len(got), len=L, e=(E / L[:, None]).astype(np.float16)))
def load(f, side=2048):
    im = ImageOps.exif_transpose(Image.open(f)).convert("RGB"); im.thumbnail((side, side)); return np.asarray(im)[:, :, ::-1].copy()
def spoil(im, r):
    k = r.uniform(0.18, 0.5); im = cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA)
    if r.random() < .5: im = cv2.GaussianBlur(im, (0, 0), r.uniform(.6, 1.4))
    return cv2.imdecode(cv2.imencode(".jpg", im, [1, int(r.integers(50, 85))])[1], 1)
rng = np.random.default_rng(3)
if which == "family":
    truth = {}
    for line in open(f"{src}/gallagher/truth.txt", encoding="latin1"):
        p = re.split(r"[\t ,]+", line.strip())
        if len(p) >= 6: truth.setdefault(p[0], []).append([float(v) for v in p[1:6]])
    for bad in (0, 1):
        for ph, (name, ts) in enumerate(sorted(truth.items())):
            f = f"{src}/gallagher/{name}"
            if not os.path.exists(f) or os.path.getsize(f) < 5000: continue
            raw = Image.open(f); ex = raw.getexif(); when = ex.get_ifd(0x8769).get(0x9003) or ex.get(306)
            try: sec = time.mktime(time.strptime(when, "%Y:%m:%d %H:%M:%S"))
            except Exception: sec = 0
            im = np.asarray(raw.convert("RGB"))[:, :, ::-1]; k = min(1, 2048 / max(im.shape[:2])); im = cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA) if k < 1 else im.copy(); W = im.shape[1]; sp = False
            if bad and rng.random() < .6: im = spoil(im, rng); sp = True
            k *= im.shape[1] / W; fs = F.find(im); used = set()
            for lx, ly, rx, ry, who in ts:
                c = np.array([(lx + rx) / 2 * k, (ly + ry) / 2 * k]); d = [np.hypot(*(np.array(q["pts"][:2]).mean(0) - c)) / max(q["w"], 1) for q in fs]; j = int(np.argmin(d)) if d else -1
                if j < 0 or d[j] > .5 or j in used: continue
                used.add(j); add(im, fs[j], int(who), bad * 10000 + ph, int(sec // 60), sp)
else:
    if which == "cfp": L = [(f, int(f.split("/")[-3])) for f in sorted(glob.glob(f"{src}/cfp/**/Images/*/*/*.jpg", recursive=True)) if "/._" not in f]; L = [x for x in L if x[1] <= 150]
    elif which == "fgnet": L = [(f, int(re.match(r"(\d+)a", os.path.basename(f).lower())[1])) for f in sorted(glob.glob(f"{src}/fgnet/**/*.[jJ][pP][gG]", recursive=True)) if re.match(r"\d+a\d+", os.path.basename(f).lower())]
    else:
        D = sorted(glob.glob(f"{src}/lfw/*")); D = [(d, sorted(glob.glob(d + "/*.jpg"))) for d in D]; many = [x for x in D if len(x[1]) >= 10]; one = [x for x in D if len(x[1]) == 1]; rng.shuffle(one)
        L = [(f, i) for i, x in enumerate(many[:120]) for f in x[1][:25]] + [(x[1][0], 1000 + i) for i, x in enumerate(one[:1200])]
    for ph, (f, who) in enumerate(L):
        im = load(f); sp = bool(rng.random() < .5)
        if sp: im = spoil(im, rng)
        fs = F.find(im)
        if not fs: continue
        c = np.array([im.shape[1], im.shape[0]]) / 2; add(im, max(fs, key=lambda q: q["w"] * q["h"] / (1 + np.hypot(*(np.array([q["x"] + q["w"] / 2, q["y"] + q["h"] / 2]) - c)) / q["w"])), who, ph, int(rng.integers(1, 3000)) * 1440, sp)
np.savez_compressed(out, **{k: np.array([r[k] for r in rows]) for k in rows[0]})
print(which, "faces", len(rows), "people", len({r["who"] for r in rows}), "clear %.0f%%" % (100 * np.mean([r["clear"] for r in rows])), "points found again %.0f%%" % (100 * np.mean([r["seen"] > 0 for r in rows])))
