"""Tries ideas on the numbers of hard.py before they are written in Kotlin."""
import sys, numpy as np
from scipy.cluster.hierarchy import linkage, fcluster
from scipy.spatial.distance import squareform
D = sys.argv[1]
def load(n):
    b = open(f"{D}/{n}.bin", "rb").read(); h = np.frombuffer(b, "<i4", 4); N = h[0]; w = 8 + h[1] + h[2] + h[3]
    a = np.frombuffer(b, "<i4", offset=16).reshape(N, w); f = np.frombuffer(b, "<f4", offset=16).reshape(N, w)
    return dict(lab=a[:, 0], photo=a[:, 1], day=a[:, 2], clear=a[:, 3] == 1, hasbody=a[:, 4] == 1, age=a[:, 5], len=f[:, 6], front=f[:, 7], emb=f[:, 8:136], body=f[:, 136:1160], colour=f[:, 1160:])
def score(lab, cl):
    ok = lab >= 0; lab, cl = lab[ok], cl[ok]; c2 = lambda n: (n * (n - 1) / 2).sum()
    t = np.unique(lab, return_inverse=True)[1]; c = np.unique(cl, return_inverse=True)[1]; M = np.zeros((t.max() + 1, c.max() + 1)); np.add.at(M, (t, c), 1)
    P = c2(M) / max(1, c2(M.sum(0))); R = c2(M) / c2(M.sum(1)); bp = (M ** 2 / np.maximum(M.sum(0), 1)).sum() / M.sum(); br = (M ** 2 / np.maximum(M.sum(1, keepdims=True), 1)).sum() / M.sum()
    big = M.sum(0) >= 3; mixed = ((M.sum(0) - M.max(0)) > 0.05 * M.sum(0)) & big
    return f"P {P*100:5.1f} R {R*100:5.1f} | B3 {bp*100:5.1f} {br*100:5.1f} F {200*bp*br/(bp+br):5.1f} | groups {int(big.sum()):3d} of {(M.sum(1)>=3).sum()} mixed {int(mixed.sum())}"
def run(S, photo, lab, tag, bars, apart=True):
    X = 1 - S.copy()
    if apart: X[(photo[:, None] == photo[None])] = 2.0
    np.fill_diagonal(X, 0); X = np.clip((X + X.T) / 2, 0, None); Z = linkage(squareform(X, checks=False), "average")
    for t in bars: print(f"  {tag:34s} bar {t:.2f}: {score(lab, fcluster(Z, 1 - t, 'distance'))}")
norm = lambda x: x / np.linalg.norm(x, axis=1, keepdims=True)

fam = load("family"); k = fam["clear"]; E, L, P = fam["emb"][k], fam["lab"][k], fam["photo"][k]; T = fam["day"][k]
print("family: clear", k.sum(), "labelled", (L >= 0).sum(), "days", (T.max() - T.min()) / 1440)
ids = [i for i in np.unique(L) if i >= 0 and (L == i).sum() >= 5]; cen = np.array([E[L == i].mean(0) for i in ids]); C = cen @ cen.T
print("mean similarity of true people:"); print("  own  ", " ".join(f"{((E[L==i]@E[L==i].T).sum()-(L==i).sum())/((L==i).sum()*((L==i).sum()-1)):.2f}" for i in ids)); np.fill_diagonal(C, -1); print("  worst", " ".join(f"{v:.2f}" for v in C.max(1))); print("  n    ", " ".join(str((L == i).sum()) for i in ids))
mu = 0.5 * norm(np.array([E[L == i].mean(0) for i in np.unique(L[L >= 0])])).mean(0)
A = norm(fam["emb"] - mu); lab, ph, tm, cl = fam["lab"], fam["photo"], fam["day"], fam["clear"]
cen = np.array([A[(lab == i) & cl].mean(0) for i in ids])
# every labelled face that is not clear, and clear ones too (left out of their own person) as a check
for tag, pick in (("weak", (lab >= 0) & ~cl), ("side", (lab >= 0) & ~cl & (fam["front"] < .45)), ("clear", (lab >= 0) & cl)):
    q = np.where(pick)[0]; S = A[q] @ cen.T
    if tag == "clear":
        for a, x in enumerate(q):
            if lab[x] in ids: k = ids.index(lab[x]); m = (lab == lab[x]) & cl; n = m.sum(); S[a, k] = (cen[k] * n - A[x]) @ A[x] / (n - 1)
    B = {}
    for name in ("colour", "body"):
        X = fam[name]; M = np.full((len(q), len(ids)), np.nan)
        for a, x in enumerate(q):
            if not fam["hasbody"][x]: continue
            for b, i in enumerate(ids):
                m = (lab == i) & cl & fam["hasbody"] & (np.abs(tm - tm[x]) <= 90) & (ph != ph[x])
                if m.any(): M[a, b] = np.sort(X[m] @ X[x])[-3:].mean()
        B[name] = M
    for a, x in enumerate(q):  # someone already in this photo with a clear face
        for b, i in enumerate(ids):
            if ((lab == i) & cl & (ph == ph[x]) & (np.arange(len(lab)) != x)).any(): S[a, b] = -1
    true = lab[q]; has = np.array([t in ids for t in true])
    print(f"{tag}: {len(q)} faces, own person known for {has.sum()}, clothes seen for {np.isfinite(B['colour']).any(1).sum()}")
    f0 = lambda name, mid, w: np.where(np.isfinite(B[name]), w * (B[name] - mid), 0.0)
    for name, X in (("face", S), ("face+colour .2", S + f0("colour", .6, .2)), ("face+colour .4", S + f0("colour", .6, .4)), ("face+body .3", S + f0("body", .33, .3)), ("face+body .5", S + f0("body", .33, .5)),
                    ("face+both", S + f0("colour", .6, .2) + f0("body", .33, .3)), ("face+both x1.5", S + f0("colour", .6, .3) + f0("body", .33, .45)), ("face+both up only", S + np.maximum(0, f0("colour", .6, .25)) + np.maximum(0, f0("body", .33, .4)))):
        r = np.argsort(-X, 1); s1 = np.take_along_axis(X, r, 1); right = np.array(ids)[r[:, 0]] == true; line = []
        for t, mg in ((.25, .05), (.25, .10), (.30, .05), (.30, .10), (.35, .10)):
            g = (s1[:, 0] >= t) & (s1[:, 0] - s1[:, 1] >= mg); line.append(f"{t}/{mg}: {g.mean()*100:3.0f}% right {right[g].mean()*100:5.1f}%")
        print(f"   {name:18s} first {right.mean()*100:.0f}% | " + " | ".join(line))
