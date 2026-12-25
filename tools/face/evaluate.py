"""Measures the converted models on LFW (public photos of public figures) and writes the embeddings
for the Kotlin clustering test (tools/face/Measure.kt). Nothing of LFW is stored in the repository."""
import os, sys, time, glob
import numpy as np, cv2, tensorflow as tf

models, lfw, out = sys.argv[1:4]
REF = np.array([[38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366], [41.5493, 92.3655], [70.7299, 92.2041]], np.float32)

class Net:
    def __init__(s, path):
        s.it = tf.lite.Interpreter(path, num_threads=4); s.it.allocate_tensors()
        s.i = s.it.get_input_details()[0]["index"]; s.o = [x["index"] for x in s.it.get_output_details()]
    def __call__(s, x):
        s.it.set_tensor(s.i, x[None].astype(np.float32)); s.it.invoke()
        return [s.it.get_tensor(o)[0] for o in s.o]

def decode(outs, thr=0.6):
    faces = []
    for stride, n in ((8, 6400), (16, 1600), (32, 400)):
        side = 640 // stride
        one = [o for o in outs if o.shape == (n, 1)]
        box = next(o for o in outs if o.shape == (n, 4)); kps = next(o for o in outs if o.shape == (n, 10))
        sc = np.sqrt(np.clip(one[0][:, 0], 0, 1) * np.clip(one[1][:, 0], 0, 1))
        for k in np.where(sc >= thr)[0]:
            r, c = divmod(k, side)
            cx, cy = (c + box[k, 0]) * stride, (r + box[k, 1]) * stride
            w, h = np.exp(box[k, 2]) * stride, np.exp(box[k, 3]) * stride
            pts = [((kps[k, 2 * j] + c) * stride, (kps[k, 2 * j + 1] + r) * stride) for j in range(5)]
            faces.append((sc[k], cx - w / 2, cy - h / 2, w, h, np.array(pts, np.float32)))
    faces.sort(key=lambda f: -f[0]); keep = []
    for f in faces:
        ok = True
        for g in keep:
            iw = min(f[1] + f[3], g[1] + g[3]) - max(f[1], g[1]); ih = min(f[2] + f[4], g[2] + g[4]) - max(f[2], g[2])
            if iw > 0 and ih > 0 and iw * ih / (f[3] * f[4] + g[3] * g[4] - iw * ih) > 0.3: ok = False; break
        if ok: keep.append(f)
    return keep

def similarity(src, dst):
    a, b = src.mean(0), dst.mean(0); s, d = src - a, dst - b
    den = (s ** 2).sum(); p = (s * d).sum() / den; q = (s[:, 0] * d[:, 1] - s[:, 1] * d[:, 0]).sum() / den
    m = np.array([[p, -q], [q, p]]); t = b - m @ a
    return np.hstack([m, t[:, None]]).astype(np.float32)

yn = Net(f"{models}/face_yunet.tflite")
sf = {k: Net(f"{models}/face_sface{k}.tflite") for k in ("",) if os.path.exists(f"{models}/face_sface{k}.tflite")}
def norm(v): return v / np.linalg.norm(v)
def embed(net, crop_bgr, flip=True):
    rgb = crop_bgr[:, :, ::-1]
    a = net(rgb)[0].reshape(-1)
    if not flip: return norm(a), np.linalg.norm(a)
    b = net(rgb[:, ::-1])[0].reshape(-1)
    return norm(norm(a) + norm(b)), np.linalg.norm(a)

files = sorted(glob.glob(f"{lfw}/*/*.jpg")); print("pictures", len(files))
E1, E2, ED, lab, nrm, crops = [], [], [], [], [], []
names = {}; miss = 0; t0 = time.time(); tdet = temb = 0
for f in files:
    im = cv2.imread(f); big = cv2.resize(im, (640, 640), interpolation=cv2.INTER_LINEAR)
    t = time.time(); fs = decode(yn(big)); tdet += time.time() - t
    if not fs: miss += 1; continue
    s = 640 / im.shape[1]
    # LFW: the labelled person is the face nearest to the centre
    best = min(fs, key=lambda q: (q[1] + q[3] / 2 - 320) ** 2 + (q[2] + q[4] / 2 - 320) ** 2)
    crop = cv2.warpAffine(im, similarity(best[5] / s, REF), (112, 112), flags=cv2.INTER_LINEAR)
    t = time.time(); e, n = embed(sf[""], crop, False); temb += time.time() - t
    e2, _ = embed(sf[""], crop)
    E1.append(e); E2.append(e2); nrm.append(n); lab.append(names.setdefault(f.split("/")[-2], len(names)))
    if "_dyn" in sf: ED.append(embed(sf["_dyn"], crop, False)[0])
    crops.append(crop)
E1, E2, lab, nrm = np.array(E1, np.float32), np.array(E2, np.float32), np.array(lab), np.array(nrm)
print(f"no face found {miss}, faces {len(lab)}, detect {tdet/len(files)*1000:.1f} ms, embed {temb/len(lab)*1000:.1f} ms")

rng = np.random.default_rng(0)
def pairs():
    by = {}
    for i, l in enumerate(lab): by.setdefault(l, []).append(i)
    g = []
    for v in by.values():
        if len(v) > 1:
            v = rng.permutation(v)[:12]; g += [(v[a], v[b]) for a in range(len(v)) for b in range(a)]
    g = np.array(g); i = rng.integers(0, len(lab), (400000, 2)); i = i[lab[i[:, 0]] != lab[i[:, 1]]]
    return g, i
G, I = pairs()
def report(tag, E):
    g, i = (E[G[:, 0]] * E[G[:, 1]]).sum(1), (E[I[:, 0]] * E[I[:, 1]]).sum(1)
    line = [f"{tag}: same mean {g.mean():.3f} p5 {np.percentile(g,5):.3f} | other mean {i.mean():.3f} sd {i.std():.3f}"]
    for far in (1e-2, 1e-3, 1e-4):
        t = np.quantile(i, 1 - far); line.append(f"FAR {far:g}: thr {t:.3f} TAR {(g>=t).mean()*100:.2f}%")
    print(" | ".join(line))
report("sface f16      ", E1); report("sface f16+flip ", E2)
if ED: report("sface dyn int8 ", np.array(ED, np.float32))

print("small / blurred faces against the full picture of another photo of the same person")
sub = rng.permutation(len(G))[:1500]
base_i = (E2[I[:4000, 0]] * E2[I[:4000, 1]]).sum(1)
def degrade(tag, fn):
    s, o, ns = [], [], []
    for k in sub:
        a, b = G[k]; e, n = embed(sf[""], fn(crops[a])); s.append(e @ E2[b]); o.append(e @ E2[I[k % len(I), 1]]); ns.append(n)
    s, o = np.array(s), np.array(o)
    print(f"  {tag}: same {s.mean():.3f} p10 {np.percentile(s,10):.3f} ok@.363 {(s>=.363).mean()*100:.1f}% | other {o.mean():.3f} max {o.max():.3f} >=.363 {(o>=.363).mean()*100:.2f}% | length {np.mean(ns):.2f}")
def low(px): return lambda c: cv2.resize(cv2.resize(c, (px, px), interpolation=cv2.INTER_AREA), (112, 112), interpolation=cv2.INTER_LINEAR)
degrade("original", lambda c: c)
for px in (64, 48, 40, 32, 24, 16): degrade(f"face crop {px}px", low(px))
for k in (5, 9, 13, 19): degrade(f"blur {k}", lambda c, k=k: cv2.GaussianBlur(c, (k, k), 0))
degrade("eyes covered", lambda c: cv2.rectangle(c.copy(), (22, 40), (90, 62), (20, 20, 20), -1))
degrade("mask", lambda c: cv2.rectangle(c.copy(), (22, 66), (90, 111), (230, 230, 230), -1))
H, hn = [], []
for c in crops:  # what a busy album adds: far away or shaken faces
    r = rng.random()
    d = low(int(rng.integers(12, 30)))(c) if r < 0.6 else cv2.GaussianBlur(c, (0, 0), float(rng.uniform(2.5, 5)))
    e, n = embed(sf[""], d); H.append(e); hn.append(n)
H, hn = np.array(H, np.float32), np.array(hn)
def look(tag, m): print(f"  {tag}: {m.mean()*100:.0f}% of hard, {np.mean(nrm >= float(tag))*100:.1f}% of normal; hard to own person sim {np.mean([(H[a]@E2[b]) for a,b in G[:4000] if m[a]]):.3f}")
for L in (10, 10.4, 10.8, 11.2, 11.6): look(f"{L}", hn >= L)
nrm.astype("<f4").tofile(f"{out}/len.bin"); hn.astype("<f4").tofile(f"{out}/hardlen.bin")
for name, E in (("one", E1), ("flip", E2), ("hard", H)):
    with open(f"{out}/{name}.bin", "wb") as fo:
        np.array([len(E), E.shape[1]], "<i4").tofile(fo); lab.astype("<i4").tofile(fo); E.astype("<f4").tofile(fo)
