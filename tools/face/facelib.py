"""The app's own way of finding and reading faces (FaceNets.kt, FaceMath.kt) in Python, for the tests.
READ=1 in the environment reads them as versions up to 1.11 did."""
import os
OLD = os.environ.get("READ") == "1"
import numpy as np, cv2, tensorflow as tf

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

def norm(v): return v / max(np.linalg.norm(v), 1e-9)

def frontal(p):
    e = p[1] - p[0]; d = float(e @ e)
    return 0.0 if d < 1e-3 else float(np.clip(1 - 2 * abs(float((p[2] - p[0]) @ e) / d - 0.5), 0, 1))

def body_box(f, W, H):
    """Chest below the face; None when too little of it is in the picture."""
    s = max(f["w"], f["h"]); cx = f["x"] + f["w"] / 2; top = f["y"] + f["h"] * 1.25
    l, r, t, b = cx - 0.9 * s, cx + 0.9 * s, top, top + 1.6 * s
    L, R, T, B = max(0, int(l)), min(W, int(r)), int(t), min(H, int(b))
    return None if R - L < 12 or B - T < 12 or (R - L) * max(0, B - T) < 0.45 * (r - l) * (b - t) else (L, T, R, B)

def colours(c):
    """Colour histogram (hue x saturation, plus grey levels) of three stripes; root for cosine use."""
    c = cv2.resize(c, (48, 48), interpolation=cv2.INTER_AREA); hsv = cv2.cvtColor(c, cv2.COLOR_BGR2HSV); out = []
    for k in range(3):
        h = hsv[k * 16:k * 16 + 16].reshape(-1, 3).astype(int); grey = (h[:, 1] < 50) | (h[:, 2] < 45)
        a = np.bincount((h[~grey, 0] * 12 // 180) * 2 + (h[~grey, 1] > 130), minlength=24); g = np.bincount(h[grey, 2] * 8 // 256, minlength=8)
        out.append(np.concatenate([a, g]).astype(np.float32))
    v = np.concatenate(out); v = np.convolve(v, [0.15, 0.7, 0.15], "same"); return norm(np.sqrt(v))

class Finder:
    def __init__(s, models):
        s.yn = Net(f"{models}/face_yunet.tflite"); s.sf = Net(f"{models}/face_sface.tflite")
        m = f"{models}/mobilenet_v3_small.tflite"; s.mb = Net(m) if os.path.exists(m) else None
    def look(s, im, scale, x=0, y=0):
        v = 640 / scale; part = im[int(y):int(np.ceil(y + v)), int(x):int(np.ceil(x + v))]
        small = cv2.resize(part, (max(1, min(640, round(part.shape[1] * scale))), max(1, min(640, round(part.shape[0] * scale)))), interpolation=cv2.INTER_AREA if scale < 1 else cv2.INTER_LINEAR)
        c = np.zeros((640, 640, 3), np.uint8); c[:small.shape[0], :small.shape[1]] = small
        return [(q[0], q[1] / scale + x, q[2] / scale + y, q[3] / scale, q[4] / scale, q[5] / scale + np.array([x, y], np.float32)) for q in decode(s.yn(c), 0.35)]
    def find(s, im):
        H, W = im.shape[:2]; long = max(H, W); fit = 640 / long; first = s.look(im, fit); found = list(first)
        if not any(q[0] >= 0.8 for q in first): found += s.look(im, fit / 2)
        if long > 800 and first and (sum(q[0] >= 0.7 for q in first) >= 3 or any(q[3] * fit < 56 for q in first)):
            z = min(1, fit * 2); v = 640 / z
            st = lambda t: [0.0] if t <= v + 1 else [(t - v) * i / max(1, int(np.ceil((t - v) / (v * 0.7)))) for i in range(max(1, int(np.ceil((t - v) / (v * 0.7)))) + 1)]
            for y in st(H):
                for x in st(W):
                    e = 4 / z
                    found += [q for q in s.look(im, z, x, y) if not ((x > 0 and q[1] < x + e) or (y > 0 and q[2] < y + e) or (x + v < W and q[1] + q[3] > x + v - e) or (y + v < H and q[2] + q[4] > y + v - e))]
        keep = []
        for f in sorted([q for q in found if q[0] >= 0.7], key=lambda q: -q[0]):
            for g in keep:
                iw = min(f[1] + f[3], g[1] + g[3]) - max(f[1], g[1]); ih = min(f[2] + f[4], g[2] + g[4]) - max(f[2], g[2]); i = max(0, iw) * max(0, ih); a, b = f[3] * f[4], g[3] * g[4]
                if i > 0.35 * (a + b - i) or i > 0.7 * min(a, b): break
            else: keep.append(f)
        return [s.read(im, f) for f in keep if min(f[3], f[4]) >= 20]
    def again(s, im, f):
        """The five points, looked up again with the face 140, 220 and 320 pixels wide."""
        got = []; x, y, w, h = f[1:5]
        for wide in (140, 220, 320):
            k = wide / max(w, h); X, Y = x + w / 2 - 320 / k, y + h / 2 - 320 / k; best = None
            c = cv2.warpAffine(im, np.array([[k, 0, -X * k], [0, k, -Y * k]], np.float32), (640, 640), flags=cv2.INTER_LINEAR) if k >= .5 else cv2.warpAffine(cv2.resize(im, None, fx=.5, fy=.5, interpolation=cv2.INTER_AREA), np.array([[2 * k, 0, -X * k], [0, 2 * k, -Y * k]], np.float32), (640, 640), flags=cv2.INTER_LINEAR)
            for q in decode(s.yn(c), 0.4):
                if abs(q[1] + q[3] / 2 - 320) < wide * .35 and abs(q[2] + q[4] / 2 - 320) < wide * .35 and wide * .55 < max(q[3], q[4]) < wide * 1.7:
                    i = max(0, min(q[1] + q[3], 320 + w * k / 2) - max(q[1], 320 - w * k / 2)) * max(0, min(q[2] + q[4], 320 + h * k / 2) - max(q[2], 320 - h * k / 2)); i /= q[3] * q[4] + w * h * k * k - i
                    if best is None or i > most: best, most = q, i
            if best is not None: got.append(best[5] / k + np.array([X, Y], np.float32))
        return np.mean(got, 0).astype(np.float32) if got else f[5]
    def read(s, im, f):
        H, W = im.shape[:2]; m = similarity(f[5] if OLD else s.again(im, f), REF); k = np.hypot(m[0, 0], m[1, 0]); src = im
        n = 1
        while k * n < 0.5: n *= 2
        if n > 1:
            src = cv2.resize(im, (max(1, W // n), max(1, H // n)), interpolation=cv2.INTER_AREA); m = m.copy(); m[:, :2] *= n
        crop = cv2.warpAffine(src, m, (112, 112), flags=cv2.INTER_LINEAR); rgb = crop[:, :, ::-1]
        a = s.sf(rgb)[0].reshape(-1); b = s.sf(rgb[:, ::-1])[0].reshape(-1); ln = float(np.linalg.norm(a)); fr = frontal(f[5])
        o = dict(score=float(f[0]), x=f[1], y=f[2], w=f[3], h=f[4], pts=f[5], emb=(norm(a) if OLD else norm(norm(a) + norm(b))).astype(np.float32), emb2=norm(norm(a) + norm(b)).astype(np.float32), len=ln, front=fr)
        o["clear"] = bool(min(f[3], f[4]) >= 30 and f[0] >= 0.78 and fr >= 0.25 and ln >= 10.8)
        q = body_box(o, W, H); o["hasbody"] = q is not None; o["body"] = np.zeros(1024, np.float32); o["colour"] = np.zeros(96, np.float32)
        if q:
            c = im[q[1]:q[3], q[0]:q[2]]; o["colour"] = colours(c).astype(np.float32)
            if s.mb and False: o["body"] = norm(s.mb(cv2.resize(c, (224, 224), interpolation=cv2.INTER_AREA)[:, :, ::-1] / 255.0)[0].reshape(-1)).astype(np.float32)
        return o

FIELDS = ("label", "photo", "day", "clear", "hasbody", "age")
FLOATS = ("len", "front", "score", "size")
BLOCKS = (("emb", 128), ("body", 1024), ("colour", 96), ("emb2", 128))
def write(path, rows):
    """int32 n, then the sizes of the BLOCKS; then per face the FIELDS (int32), FLOATS and BLOCKS (float32)."""
    with open(path, "wb") as o:
        np.array([len(rows)] + [n for _, n in BLOCKS], "<i4").tofile(o)
        for r in rows:
            r["size"] = min(r["w"], r["h"])
            np.array([int(r[k]) for k in FIELDS], "<i4").tofile(o); np.array([r[k] for k in FLOATS], "<f4").tofile(o)
            for k, _ in BLOCKS: r[k].astype("<f4").tofile(o)
def read(path):
    b = open(path, "rb").read(); h = np.frombuffer(b, "<i4", 1 + len(BLOCKS)); w = len(FIELDS) + len(FLOATS) + int(h[1:].sum()); off = 4 * len(h)
    a, f = (np.frombuffer(b, t, offset=off).reshape(h[0], w) for t in ("<i4", "<f4")); d = {k: a[:, i] for i, k in enumerate(FIELDS)}; c = len(FIELDS)
    for k in FLOATS: d[k] = f[:, c]; c += 1
    for k, n in BLOCKS: d[k] = f[:, c:c + n]; c += n
    d["clear"], d["hasbody"] = d["clear"] == 1, d["hasbody"] == 1
    return d
