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
bars = np.arange(.40, .70, .04)
def variants(E, L, P, tag, bars=bars):
    S = E @ E.T; run(S, P, L, tag + " plain", bars)
    # strict groups first, one vote each
    X = 1 - S.copy(); X[P[:, None] == P[None]] = 2; np.fill_diagonal(X, 0); X = np.clip((X + X.T) / 2, 0, None)
    g = fcluster(linkage(squareform(X, checks=False), "average"), 1 - .60, "distance") - 1; U = np.array([E[g == i].mean(0) for i in range(g.max() + 1)]); n = np.bincount(g)
    print(f"  strict groups {len(U)}, {score(L, g)}")
    mu = norm(U).mean(0)
    for b in (0.5, 1.0): Q = norm(E - b * mu); run(Q @ Q.T, P, L, f"{tag} centred x{b}", np.arange(.24, .60, .06))
    # own level: how alike a face is to its nearest other groups (CSLS)
    A = E @ norm(U).T; A[np.arange(len(E)), g] = -1
    for K in (5, 10, 20):
        if len(U) <= K + 2: continue
        r = np.sort(A, 1)[:, -K:].mean(1)
        for w in (0.5, 1.0): run(S - w * (r[:, None] + r[None]) / 2, P, L, f"{tag} csls{K} x{w}", np.arange(.0, .42, .06) + (0.15 if w == .5 else 0))
    # known strangers: faces that share a photo
    same = P[:, None] == P[None]; np.fill_diagonal(same, False); h = E @ mu / np.linalg.norm(mu)
    i, j = np.where(np.triu(same)); s = S[i, j]
    if len(s) > 30:
        a = np.c_[np.ones(len(s)), h[i] * h[j], h[i] + h[j]]; w = np.linalg.lstsq(a, s, rcond=None)[0]; print(f"  strangers in a photo {len(s)}: mean {s.mean():.3f} sd {s.std():.3f}; explained by commonness {1-((s-a@w)**2).mean()/s.var():.2f}, weights {w.round(3)}")
        m = w[0] + w[1] * h[:, None] * h[None] + w[2] * (h[:, None] + h[None]); run(S - m, P, L, tag + " minus stranger level", np.arange(.12, .50, .05))
variants(E, L, P, "family")
fg = load("fgnet"); cf = load("cfp"); rng = np.random.default_rng(1); acc = {}
def album(r):
    who = r.choice(np.unique(fg["lab"]), 12, replace=False); a = np.isin(fg["lab"], who) & fg["clear"]
    ot = r.choice(np.unique(cf["lab"]), 30, replace=False); b = np.isin(cf["lab"], ot) & cf["clear"]
    return np.r_[fg["emb"][a], cf["emb"][b]], np.r_[fg["lab"][a], cf["lab"][b] + 1000], np.arange(a.sum() + b.sum()), np.r_[fg["day"][a], cf["day"][b]]
for t in range(2):
    E, L, P, T = album(rng); print(f"growing up, album {t}: {len(E)} faces"); variants(E, L, P, "fg")
