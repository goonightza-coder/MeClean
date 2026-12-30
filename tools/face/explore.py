"""explore.py <dir with npz>: which reading of a face and which way of learning a person gives the most
unclear faces to the right person, at the same rate of wrong names. The labels only serve to judge."""
import glob, os, sys
import numpy as np
Z = {os.path.basename(f)[:-4]: dict(np.load(f)) for f in glob.glob(sys.argv[1] + "/*.npz")}
nz = lambda x: x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-9)
def feats(d):
    s, a = d["s"], d["a"]; S, SF, A, AF = s[:, 0], nz(s[:, 2] + s[:, 3]), a[:, 0], nz(a[:, 2] + a[:, 3])
    return {"SFace (now)": S, "SFace points again": s[:, 2], "SFace points+mirror": SF, "Aura": A, "Aura points again": a[:, 2], "Aura points+mirror": AF,
        "both": nz(np.hstack([S, A])), "both points again": nz(np.hstack([s[:, 2], a[:, 2]])), "both points+mirror": nz(np.hstack([SF, AF])), "both p+m, Aura x1.3": nz(np.hstack([SF, 1.3 * AF])), "both p+m, Aura x.7": nz(np.hstack([SF, .7 * AF]))}
print("== pairs: how many of the same person are above the bar that 1 in 1000 / 10000 strangers reach")
FE = {k: feats(d) for k, d in Z.items()}
for name in next(iter(FE.values())):
    o = []
    for k, d in Z.items():
        X = FE[k][name]; X = nz(X - .7 * X.mean(0)); w = d["who"]; iu = np.triu_indices(len(w), 1); s = (X @ X.T)[iu]; same = w[iu[0]] == w[iu[1]]; ph = d["photo"] % 10000; ok = ~(same & (ph[iu[0]] == ph[iu[1]])); weak = ~d["clear"][iu[0]] | ~d["clear"][iu[1]]
        r = []
        for q in (~weak, weak):
            q = q & ok; n = s[q & ~same]; p = s[q & same]; r += [100 * np.mean(p >= np.quantile(n, 1 - f)) for f in (1e-3, 1e-4)] if len(p) and len(n) else [0, 0]
        o.append("%s clear %.0f/%.0f weak %.0f/%.0f" % (k, *r))
    print("%-24s" % name, " | ".join(o))
# ---- albums: some people are known (clear faces with a name), the rest are strangers
def albums():
    r = np.random.default_rng(1)
    for k, d in Z.items():
        idx = [np.where(d["photo"] < 10000)[0], np.where(d["photo"] >= 10000)[0]] if k == "family" else [np.arange(len(d["who"]))]
        for v, I in enumerate(idx):
            w = d["who"][I]; c = d["clear"][I]; P = [p for p in np.unique(w) if (c & (w == p)).sum() >= 3]
            for t in range(6):
                n = {"family": len(P) if t < 2 else len(P) * 2 // 3, "lfw": 60, "cfp": 40, "fgnet": 25}[k]; kn = r.choice(P, n, replace=False)
                J = I if k in ("family", "lfw") else I[np.isin(w, np.concatenate([kn, r.choice(np.unique(w), 40)]))]
                yield k + ("-bad" if v else ""), d, J, kn
AL = list(albums())
def gallery(d, J, kn, most):
    r = np.random.default_rng(7); w = d["who"][J]; c = d["clear"][J]; g = []
    for p in kn: q = np.where(c & (w == p))[0]; g += list(q if len(q) <= most else r.choice(q, most, replace=False))
    g = np.array(sorted(g)); left = np.ones(len(J), bool); left[g] = False; left &= ~c | ~np.isin(w, kn)   # what is over: unclear faces, and all faces of strangers
    return g, np.where(left)[0]
def closest(Xt, Xg, yg, ps, part=.1, least=3):
    S = Xt @ Xg.T; o = np.zeros((len(Xt), len(ps)), np.float32)
    for i, p in enumerate(ps): s = -np.sort(-S[:, yg == p], 1); k = min(s.shape[1], max(least, int(np.ceil(part * s.shape[1])))); o[:, i] = s[:, :k].mean(1)
    return o
def whiten(Xg, yg, lam):
    """Directions in which pictures of one person differ count less."""
    R = np.vstack([Xg[yg == p] - Xg[yg == p].mean(0) for p in np.unique(yg)]); C = R.T @ R / max(1, len(R) - len(np.unique(yg))); m = np.trace(C) / len(C); n = len(R); C = C * n / (n + lam) + np.eye(len(C)) * m * lam / (n + lam)
    e, V = np.linalg.eigh(C); return (V * np.sqrt(m / e)) @ V.T
def ridge(Xt, Xg, yg, ps, lam, extra=None):
    """One against all others: what sets this person apart."""
    X = Xg if extra is None else np.vstack([Xg, extra]); y = yg if extra is None else np.concatenate([yg, np.full(len(extra), -99)]); K = X @ X.T; o = np.zeros((len(Xt), len(ps)), np.float32); Kt = Xt @ X.T
    for i, p in enumerate(ps):
        t = np.where(y == p, 1., -1.); wt = np.where(y == p, .5 / (y == p).sum(), .5 / max(1, (y != p).sum())) * len(y); sw = np.sqrt(wt); b = (wt * t).sum() / wt.sum()
        a = np.linalg.solve(K * sw[:, None] * sw[None] + lam * np.eye(len(y)), sw * (t - b)) * sw; o[:, i] = Kt @ a + b
    return o
def lead(S, k): b = np.sort(S, 1); b2 = b[:, -2:-1] if S.shape[1] > 1 else b[:, -1:] * 0; top = S.argmax(1); return S.max(1) + k * (S.max(1) - b2[:, 0]), top
def run(fe, most=400, how="now", lam=30., ctx=0., again=0, mix=.5, ln=0.):
    out = []
    for name, d, J, kn in AL:
        X = FE[name.split("-")[0]][fe][J]; g, l = gallery(d, J, kn, most); mid = X[d["clear"][J]].mean(0); X = nz(X - .7 * mid); w = d["who"][J]; yg = w[g]; ph = d["photo"][J]; mi = d["minute"][J]
        def score(X, g, yg):
            Y = X
            if how in ("white", "white+ridge"): W = whiten(X[g], yg, lam); Y = nz(X @ W)
            S = closest(Y[l], Y[g], yg, kn)
            if how in ("ridge", "white+ridge"): S = (1 - mix) * S + mix * .5 * ridge(Y[l], Y[g], yg, kn, 1.)
            return S
        S = score(X, g, yg); inp = [set(ph[g][yg == p]) for p in kn]; ban = np.array([[ph[i] in s for s in inp] for i in l]); S = np.where(ban, -1, S)
        if ctx: # seen within two hours in another picture
            T = [mi[g][yg == p] for p in kn]; S = S + ctx * np.array([[mi[i] > 0 and np.min(np.abs(t - mi[i])) <= 120 for t in T] for i in l])
        for _ in range(again): # sure ones become examples
            sc, top = lead(S, .5); sure = sc >= .62
            if not sure.any(): break
            S2 = score(X, np.concatenate([g, l[sure]]), np.concatenate([yg, kn[top[sure]]])); S2[sure] = S[sure]; S = np.where(ban, -1, S2)
        sc, top = lead(S, .5); sc = sc + ln * np.clip(d["slen"][J][l, 0] - 10.8, -3, 0); tr = w[l]; out.append((name, sc, kn[top] == tr, np.isin(tr, kn)))
    return out
def report(tag, o):
    sc = np.concatenate([x[1] for x in o]); ok = np.concatenate([x[2] for x in o]); kn = np.concatenate([x[3] for x in o]); nm = np.concatenate([[x[0]] * len(x[1]) for x in o]); s = []
    for lim in (.01, .03):
        i = np.argsort(-sc); wr = np.cumsum(~ok[i]) / np.arange(1, len(i) + 1); q = np.where(wr <= lim)[0]; bar = sc[i[q[-1]]] if len(q) else 9
        s.append("wrong<=%d%%: bar %.2f all %.1f | " % (lim * 100, bar, 100 * np.mean((sc >= bar)[kn] & ok[kn])) + " ".join("%s %.0f(%.0f)" % (k, 100 * np.mean((sc >= bar)[kn & (nm == k)] & ok[kn & (nm == k)]), 100 * np.mean(~ok[(nm == k) & (sc >= bar)]) if ((nm == k) & (sc >= bar)).any() else 0) for k in dict.fromkeys(nm)))
    r1 = np.mean(ok[kn]) * 100; print("%-44s best guess right %.1f%% | %s" % (tag, r1, " || ".join(s)), flush=True)
print("== albums: named(wrong) of the unclear faces, one bar for all")
for f in next(iter(FE.values())): report(f, run(f))
for f in ("SFace (now)", "both points+mirror", "Aura points+mirror"):
    print("== learning, with", f)
    for m in (3, 5, 10, 20, 400): report("%d clear faces each, now" % m, run(f, m))
    for lam in (10., 100., 400.): report("white %g" % lam, run(f, how="white", lam=lam))
    for mx in (.3, .5, .8): report("ridge mix %g" % mx, run(f, how="ridge", mix=mx))
    report("white 100 + ridge .5", run(f, how="white+ridge", lam=100.)); report("ridge .5, 10 each", run(f, 10, "ridge")); report("white 100, 10 each", run(f, 10, "white", 100.))
    for c in (.03, .06, .1): report("same hours +%g" % c, run(f, ctx=c))
    for a in (1, 3): report("sure ones become examples x%d" % a, run(f, again=a))
    for g in (-.02, .02, .04): report("clarity %g" % g, run(f, ln=g))
