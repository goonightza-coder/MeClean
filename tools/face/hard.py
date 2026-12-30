"""Harder tests than LFW, for measuring only: nothing of these pictures is stored, cached or published.

FG-NET    82 people, each from childhood on, age in the file name
CFP       500 people, 10 frontal and 4 side views each
Gallagher a real family album: 589 photos, 32 people, same clothes in photos of one event
Writes the numbers Measure.kt needs: python hard.py <models> <dir with fgnet/ cfp/ gallagher/> <out>"""
import glob, os, re, sys, time
import numpy as np, cv2
sys.argv = [sys.argv[0]] + sys.argv[1:]
from facelib import Finder, FIELDS, write, body_box
from PIL import Image, ImageOps

models, src, out = sys.argv[1:4]
F = Finder(models)
rng = np.random.default_rng(0)

def load(f, side=2048):
    im = ImageOps.exif_transpose(Image.open(f)).convert("RGB"); im.thumbnail((side, side))
    return np.asarray(im)[:, :, ::-1].copy()

# ---------------------------------------------------------------- FG-NET
rows = []; miss = 0; born = {}
for f in sorted(glob.glob(f"{src}/fgnet/**/*.JPG", recursive=True) + glob.glob(f"{src}/fgnet/**/*.jpg", recursive=True)):
    m = re.match(r"(\d+)a(\d+)", os.path.basename(f).lower())
    if not m: continue
    who, age = int(m[1]), int(m[2]); born.setdefault(who, int(rng.integers(0, 40)))
    im = load(f); fs = F.find(im)
    if not fs: miss += 1; continue
    b = max(fs, key=lambda q: q["w"] * q["h"]); b.update(label=who, photo=len(rows), day=(born[who] + age) * 365 + int(rng.integers(0, 365)), age=age); rows.append(b)
print(f"FG-NET faces {len(rows)}, none found {miss}, clear {np.mean([r['clear'] for r in rows])*100:.0f}%")
write(f"{out}/fgnet.bin", rows)
E = np.array([r["emb"] for r in rows]); E2 = np.array([r["emb2"] for r in rows]); L = np.array([r["label"] for r in rows]); A = np.array([r["age"] for r in rows]); C = np.array([r["clear"] for r in rows])
def pct(x): return "n=%d mean %.3f p10 %.3f p50 %.3f p90 %.3f" % (len(x), x.mean(), *np.percentile(x, [10, 50, 90])) if len(x) > 5 else "n=%d" % len(x)
for name, X in (("one", E), ("flip", E2)):
    S = X @ X.T; iu = np.triu_indices(len(L), 1); s = S[iu]; same = L[iu[0]] == L[iu[1]]; a0, a1 = np.minimum(A[iu[0]], A[iu[1]]), np.maximum(A[iu[0]], A[iu[1]]); ok = C[iu[0]] & C[iu[1]]
    print("==", name, "same person by youngest age and gap")
    for lo, hi in ((0, 2), (3, 6), (7, 12), (13, 18), (19, 99)):
        for g0, g1 in ((0, 1), (2, 3), (4, 6), (7, 12), (13, 60)):
            q = same & ok & (a0 >= lo) & (a0 <= hi) & (a1 - a0 >= g0) & (a1 - a0 <= g1)
            if q.sum() > 5: print(f"  young {lo}-{hi} gap {g0}-{g1}: {pct(s[q])} >=.45 {(s[q]>=.45).mean()*100:.0f}% >=.36 {(s[q]>=.36).mean()*100:.0f}%")
    for lo, hi in ((0, 2), (3, 6), (7, 12), (13, 18), (19, 99)):
        q = ~same & ok & (a0 >= lo) & (a1 <= hi)
        print(f"  different people, both {lo}-{hi}: {pct(s[q])} p99 {np.percentile(s[q],99):.3f} p99.9 {np.percentile(s[q],99.9):.3f} >=.45 {(s[q]>=.45).mean()*100:.3f}%")

# ---------------------------------------------------------------- CFP
rows = []; miss = {"frontal": 0, "profile": 0}
for f in sorted(glob.glob(f"{src}/cfp/**/Images/*/*/*.jpg", recursive=True)):
    if "/._" in f: continue
    kind = f.split("/")[-2]; who = int(f.split("/")[-3])
    if who > 200: continue
    fs = F.find(load(f))
    if not fs: miss[kind] += 1; continue
    b = max(fs, key=lambda q: q["w"] * q["h"]); b.update(label=who, photo=len(rows), day=int(rng.integers(0, 3000)), age=0 if kind == "frontal" else 1); rows.append(b)
write(f"{out}/cfp.bin", rows)
E = np.array([r["emb"] for r in rows]); E2 = np.array([r["emb2"] for r in rows]); L = np.array([r["label"] for r in rows]); P = np.array([r["age"] for r in rows]) == 1; FR = np.array([r["front"] for r in rows]); LN = np.array([r["len"] for r in rows]); C = np.array([r["clear"] for r in rows])
print(f"CFP faces {len(rows)} missed {miss}; clear: frontal {C[~P].mean()*100:.0f}% side {C[P].mean()*100:.0f}%; frontalness frontal {np.percentile(FR[~P],[5,50])} side {np.percentile(FR[P],[50,90,95])}; length frontal {np.median(LN[~P]):.2f} side {np.median(LN[P]):.2f}")
for name, X in (("one", E), ("flip", E2)):
    S = X @ X.T; same = L[:, None] == L[None, :]; np.fill_diagonal(same, False); off = L[:, None] != L[None, :]
    for t, a, b in (("front-front", ~P, ~P), ("side-front", P, ~P), ("side-side", P, P)):
        s, o = S[np.ix_(a, b)][same[np.ix_(a, b)]], S[np.ix_(a, b)][off[np.ix_(a, b)]]
        print(f"  {name} {t}: same {pct(s)} | other mean {o.mean():.3f} p99 {np.percentile(o,99):.3f} p99.9 {np.percentile(o,99.9):.3f}")
    cen = np.array([X[(L == w) & ~P].mean(0) for w in np.unique(L)]); sc = X[P] @ cen.T; r = np.argsort(-sc, 1); top = np.unique(L)[r[:, 0]] == L[P]; s1 = np.take_along_axis(sc, r, 1)
    for t in (.25, .30, .35, .39, .45):
        for mg in (.05, .10):
            q = (s1[:, 0] >= t) & (s1[:, 0] - s1[:, 1] >= mg); print(f"  {name} side face to person: bar {t} margin {mg}: given {q.mean()*100:.1f}% right {top[q].mean()*100:.2f}%")

# ---------------------------------------------------------------- LFW: every picture as it is and as a small or shaken one
r = np.random.default_rng(8); rows = []; D = [sorted(glob.glob(d + "/*.jpg")) for d in sorted(glob.glob(f"{src}/lfw/*"))]; one = [d for d in D if len(d) == 1]; r.shuffle(one)
for who, l in enumerate([d for d in D if len(d) >= 4] + one[:1500]):
    for f in l[:40]:
        im = load(f)
        for bad in (0, 1):
            if bad:
                k = r.uniform(0.18, 0.5); im = cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA)
                if r.random() < .5: im = cv2.GaussianBlur(im, (0, 0), r.uniform(.6, 1.4))
            fs = F.find(im)
            if not fs: continue
            c = np.array([im.shape[1], im.shape[0]]) / 2; b = min(fs, key=lambda q: np.hypot(*(np.array([q["x"] + q["w"] / 2, q["y"] + q["h"] / 2]) - c)))
            b.update(label=who, photo=len(rows), day=int(r.integers(14000, 17000)), age=bad); rows.append(b)
write(f"{out}/lfw.bin", rows); print("LFW faces", len(rows), "clear", [round(float(np.mean([q["clear"] for q in rows if q["age"] == b])), 2) for b in (0, 1)])

# ---------------------------------------------------------------- family album
truth = {}
for line in open(f"{src}/gallagher/truth.txt", encoding="latin1"):
    p = re.split(r"[\t ,]+", line.strip())
    if len(p) >= 6: truth.setdefault(p[0], []).append([float(v) for v in p[1:6]])
def album(bad):
    """bad: half of the photos are small or shaken, as pictures from chats and quick shots are."""
    r = np.random.default_rng(4); rows = []; missed = extra = 0
    for ph, (name, ts) in enumerate(sorted(truth.items())):
        f = f"{src}/gallagher/{name}"
        if not os.path.exists(f) or os.path.getsize(f) < 5000: continue
        raw = Image.open(f); ex = raw.getexif(); when = ex.get_ifd(0x8769).get(0x9003) or ex.get(306)
        try: sec = time.mktime(time.strptime(when, "%Y:%m:%d %H:%M:%S"))
        except Exception: sec = 0
        im = np.asarray(raw.convert("RGB"))[:, :, ::-1]; k = min(1, 2048 / max(im.shape[:2])); spoil = bad and r.random() < 0.5
        if spoil: k = r.uniform(0.18, 0.5) * 2048 / max(im.shape[:2])
        im = cv2.resize(im, None, fx=k, fy=k, interpolation=cv2.INTER_AREA) if k < 1 else im.copy()
        if spoil and r.random() < 0.5: im = cv2.GaussianBlur(im, (0, 0), r.uniform(0.6, 1.4))
        fs = F.find(im); used = set()
        for lx, ly, rx, ry, who in ts:
            c = np.array([(lx + rx) / 2 * k, (ly + ry) / 2 * k]); d = [np.hypot(*(np.array(q["pts"][:2]).mean(0) - c)) / max(q["w"], 1) for q in fs]
            j = int(np.argmin(d)) if d else -1
            if j < 0 or d[j] > 0.5 or j in used: missed += 1; continue
            used.add(j); fs[j].update(label=int(who), photo=ph, day=int(sec // 60), age=int(spoil)); rows.append(fs[j])
        for j, q in enumerate(fs):
            if j not in used: extra += 1; q.update(label=-1, photo=ph, day=int(sec // 60), age=int(spoil)); rows.append(q)  # not labelled: unknown who
    K = [q for q in rows if q["label"] >= 0]
    print(f"family{' with bad photos' if bad else ''}: labelled faces found {len(K)}, missed {missed}, not labelled {extra}, clear {np.mean([q['clear'] for q in K])*100:.0f}%")
    return rows
write(f"{out}/family.bin", album(False))
write(f"{out}/familybad.bin", album(True))
