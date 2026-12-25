"""Tries ideas on the numbers of hard.py before they are written in Kotlin."""
import sys, numpy as np
from facelib import read
D = sys.argv[1]; norm = lambda x: x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-9)
def centre(X, L, C, few=20):
    m = np.array([norm(X[(L == i) & C].mean(0)) for i in np.unique(L[C & (L >= 0)])]); return norm(X - 0.7 * m.sum(0) / (len(m) + few))
def best(s, second, right, levels=(.995, .98, .95, .90)):
    """most faces that can be given a name while this part of them is right"""
    out = []
    for lv in levels:
        top = (0, 0, 0)
        for mg in (0, .02, .04, .06, .08, .12):
            ok = s - second >= mg
            for t in np.arange(-.05, .7, .01):
                g = ok & (s >= t); n = g.sum()
                if n >= 5 and right[g].mean() >= lv: top = max(top, (n / len(s), round(t, 2), mg)); break
        out.append("%2.0f%%@%.2f/%.2f" % (top[0] * 100, top[1], top[2]))
    return " ".join(out)
def topk(S, own, ids, k):
    """S: faces x examples, own: person of every example -> faces x persons, mean of the k most alike examples"""
    out = np.full((S.shape[0], len(ids)), -1.0)
    for j, i in enumerate(ids):
        x = S[:, own == i]
        if x.shape[1]: out[:, j] = np.sort(x, 1)[:, -k:].mean(1)
    return out
def test(tag, d, emb="emb", clothes=None):
    X, L, C, P, T = d[emb], d["label"], d["clear"], d["photo"], d["day"]; A = centre(X, L, C)
    ids = np.array([i for i in np.unique(L) if i >= 0 and ((L == i) & C).sum() >= 3]); weak = np.where((L >= 0) & ~C & np.isin(L, ids))[0]; clear = (L >= 0) & C
    print(f"== {tag} {emb}: weak {len(weak)} of {((L>=0)).sum()} labelled, not labelled {(L<0).sum()}, people {len(ids)}")
    for m in (0, 5, 10, 20):
        res = {}
        for rep in range(1 if m == 0 else 5):
            r = np.random.default_rng(rep); told = np.concatenate([r.permutation(weak[L[weak] == i])[:min(m, (L[weak] == i).sum() // 2)] for i in ids]).astype(int) if m else np.array([], int)
            q = np.setdiff1d(weak, told); ex = np.r_[np.where(clear)[0], told]; ex = ex[np.isin(L[ex], ids)]
            S = A[q] @ A[ex].T; S[P[q][:, None] == P[ex][None]] = -1
            ways = {"mean": np.array([[S[a, (L[ex] == i)].mean() for i in ids] for a in range(len(q))])}
            for k in (1, 3, 5, 10): ways[f"top{k}"] = topk(S, L[ex], ids, k)
            ways["mean+top3"] = (ways["mean"] + ways["top3"]) / 2
            w = ways["top3"].copy(); n = np.array([(L[ex] == i).sum() for i in ids]); ways["top3-log n"] = w - .02 * np.log(n)[None]
            nex = np.maximum(3, (n * .1).astype(int)); ways["top10%"] = np.stack([topk(S, L[ex], ids, int(z))[:, j] for j, z in enumerate(nex)], 1)
            if clothes is not None:
                for name in clothes:
                    B = d[name]; hb = d["hasbody"]; M = np.full((len(q), len(ids)), np.nan)
                    near = (np.abs(T[q][:, None] - T[ex][None]) <= 90) & (P[q][:, None] != P[ex][None]) & hb[q][:, None] & hb[ex][None]; Z = np.where(near, B[q] @ B[ex].T, np.nan)
                    for j, i in enumerate(ids):
                        z = Z[:, L[ex] == i]
                        if z.shape[1]: M[:, j] = np.nan_to_num(np.sort(np.nan_to_num(z, nan=-9), 1)[:, -1], nan=-9)
                    mid = {"colour": .6, "body": .33}[name]; add = np.where(M > -5, M - mid, 0)
                    for g in (.2, .4): ways[f"mean+top3 {name} {g}"] = ways["mean+top3"] + g * add
            # already in the photo with a clear face
            taken = np.array([[((P == P[x]) & clear & (L == i)).any() for i in ids] for x in q])
            for k, W in ways.items():
                W = np.where(taken, -1, W); o = np.sort(W, 1); right = ids[W.argmax(1)] == L[q]; res.setdefault(k, []).append((o[:, -1], o[:, -2], right))
        for k, v in res.items():
            s, t, rt = (np.concatenate([x[i] for x in v]) for i in range(3)); print(f"  told {m:2d} {k:22s} first guess right {rt.mean()*100:3.0f}% | named at 99.5/98/95/90% right: {best(s, t, rt)}")
fam, bad, cfp = read(f"{D}/family.bin"), read(f"{D}/familybad.bin"), read(f"{D}/cfp.bin")
print("sizes of weak faces", np.percentile(bad["size"][~bad["clear"]], [10, 50, 90]), "length", np.percentile(bad["len"][~bad["clear"]], [10, 50, 90]), "front", np.percentile(bad["front"][~bad["clear"]], [10, 50, 90]))
test("family", fam, clothes=("colour", "body")); test("family, bad photos", bad, clothes=("colour", "body")); test("family, bad photos", bad, "emb2")
# side views: 60 people, their clear faces known, some of the side ones told
keep = cfp["label"] <= 60; c = {k: v[keep] for k, v in cfp.items()}; c["clear"] = c["age"] == 0
for e in ("emb", "emb2"):
    A = centre(c[e], c["label"], c["clear"]); L = c["label"]; F, S = np.where(c["age"] == 0)[0], np.where(c["age"] == 1)[0]; ids = np.unique(L)
    for m in (0, 1, 2):
        told = np.concatenate([S[L[S] == i][:m] for i in ids]).astype(int); q = np.setdiff1d(S, np.concatenate([S[L[S] == i][:2] for i in ids])); ex = np.r_[F, told]; W = A[q] @ A[ex].T
        for k in (1, 3, 5): w = topk(W, L[ex], ids, k); o = np.sort(w, 1); print(f"side views {e} told {m} top{k}: first {(ids[w.argmax(1)]==L[q]).mean()*100:.0f}% | {best(o[:,-1], o[:,-2], ids[w.argmax(1)]==L[q])}")
        w = np.stack([(A[q] @ A[ex[L[ex] == i]].T).mean(1) for i in ids], 1); o = np.sort(w, 1); print(f"side views {e} told {m} mean: first {(ids[w.argmax(1)]==L[q]).mean()*100:.0f}% | {best(o[:,-1], o[:,-2], ids[w.argmax(1)]==L[q])}")
# which faces should count as clear: how far is a face of this kind from its own person and from others
A = centre(bad["emb"], bad["label"], bad["clear"]); L = bad["label"]; C = bad["clear"]; ids = [i for i in np.unique(L) if i >= 0 and ((L == i) & C).sum() >= 5]; cen = np.array([A[(L == i) & C].mean(0) for i in ids]); k = np.isin(L, ids); W = A @ cen.T; own = np.array([W[a, ids.index(L[a])] if k[a] else 0 for a in range(len(L))]); W2 = W.copy()
for a in np.where(k)[0]: W2[a, ids.index(L[a])] = -1
oth = W2.max(1)
for lo, hi in ((8, 9), (9, 9.5), (9.5, 10), (10, 10.4), (10.4, 10.8), (10.8, 11.2), (11.2, 12), (12, 20)):
    g = k & (bad["len"] >= lo) & (bad["len"] < hi)
    if g.sum() > 5: print(f"length {lo}-{hi}: n {g.sum()} own {own[g].mean():.2f} best other {oth[g].mean():.2f} own wins {(own[g]>oth[g]).mean()*100:.0f}%  by .1 {(own[g]>oth[g]+.1).mean()*100:.0f}%")
for lo, hi in ((20, 25), (25, 30), (30, 36), (36, 45), (45, 60), (60, 900)):
    g = k & (bad["size"] >= lo) & (bad["size"] < hi)
    if g.sum() > 5: print(f"size {lo}-{hi}: n {g.sum()} own {own[g].mean():.2f} best other {oth[g].mean():.2f} own wins {(own[g]>oth[g]).mean()*100:.0f}%")
