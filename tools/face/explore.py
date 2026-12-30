"""explore.py <dir with npz>: which reading of a face and which way of learning a person gives the most
unclear faces to the right person, at the same rate of wrong names. The labels only serve to judge."""
import glob, os, sys
import numpy as np
Z = {os.path.basename(f)[:-4]: dict(np.load(f)) for f in glob.glob(sys.argv[1] + "/*.npz")}
nz = lambda x: x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-9)
V = ["now", "p140", "p220", "p320", "pmean", "pmean+now"]
def feats(d):
    e = d["e"].astype(np.float32); o = {}
    for i, v in enumerate(V): o[v] = e[:, 2 * i]; o[v + " mirror"] = nz(e[:, 2 * i] + e[:, 2 * i + 1])
    o["pmean moved a little"] = nz(e[:, 8] + e[:, 12::2].sum(1)); o["pmean moved, mirror"] = nz(e[:, 8] + e[:, 9] + e[:, 12:].sum(1)); o["p140+220+320"] = nz(e[:, 2] + e[:, 4] + e[:, 6]); o["now+p140+220+320 mirror"] = nz(e[:, :8].sum(1)); return o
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
def run(fe, most=400, how="now", lam=30., ctx=0., again=0, mix=.5, ln=0., le=.5, part=.1, least=3, pile=0., sure=.62):
    out = []
    for name, d, J, kn in AL:
        lenq = d["len"][:, 0]
        X = FE[name.split("-")[0]][fe][J]; g, l = gallery(d, J, kn, most); mid = X[d["clear"][J]].mean(0); X = nz(X - .7 * mid); w = d["who"][J]; yg = w[g]; ph = d["photo"][J]; mi = d["minute"][J]
        def score(X, g, yg):
            Y = X
            if how in ("white", "white+ridge"): W = whiten(X[g], yg, lam); Y = nz(X @ W)
            S = closest(Y[l], Y[g], yg, kn, part, least)
            if how in ("ridge", "white+ridge"): S = (1 - mix) * S + mix * .5 * ridge(Y[l], Y[g], yg, kn, 1.)
            return S
        S = score(X, g, yg); inp = [set(ph[g][yg == p]) for p in kn]; ban = np.array([[ph[i] in s for s in inp] for i in l]); S = np.where(ban, -1, S)
        if ctx: # seen within two hours in another picture
            T = [mi[g][yg == p] for p in kn]; S = S + ctx * np.array([[mi[i] > 0 and np.min(np.abs(t - mi[i])) <= 120 for t in T] for i in l])
        if pile: # alike faces speak together: same person when more alike than [pile], never two of one photo
            Q = X[l] @ X[l].T; Q[ph[l][:, None] == ph[l][None]] = -1; np.fill_diagonal(Q, 1); M = np.where(Q >= pile, Q, 0) ** 2; S = np.where(ban, -1, (M @ np.where(ban, 0, S)) / M.sum(1, keepdims=True))
        for _ in range(again): # sure ones become examples
            sc, top = lead(S, le); q_ = sc + ln * np.clip(lenq[J][l] - 10.8, -3, 0) >= sure
            if not q_.any(): break
            S2 = score(X, np.concatenate([g, l[q_]]), np.concatenate([yg, kn[top[q_]]])); S2[q_] = S[q_]; S = np.where(ban, -1, S2)
        sc, top = lead(S, le); sc = sc + ln * np.clip(lenq[J][l] - 10.8, -3, 0); tr = w[l]; out.append((name, sc, kn[top] == tr, np.isin(tr, kn)))
    return out
def report(tag, o):
    sc = np.concatenate([x[1] for x in o]); ok = np.concatenate([x[2] for x in o]); kn = np.concatenate([x[3] for x in o]); nm = np.concatenate([[x[0]] * len(x[1]) for x in o]); s = []
    for lim in (.01, .03):
        i = np.argsort(-sc); wr = np.cumsum(~ok[i]) / np.arange(1, len(i) + 1); q = np.where(wr <= lim)[0]; bar = sc[i[q[-1]]] if len(q) else 9
        s.append("wrong<=%d%%: bar %.2f all %.1f | " % (lim * 100, bar, 100 * np.mean((sc >= bar)[kn] & ok[kn])) + " ".join("%s %.0f(%.0f)" % (k, 100 * np.mean((sc >= bar)[kn & (nm == k)] & ok[kn & (nm == k)]), 100 * np.mean(~ok[(nm == k) & (sc >= bar)]) if ((nm == k) & (sc >= bar)).any() else 0) for k in dict.fromkeys(nm)))
    r1 = np.mean(ok[kn]) * 100; print("%-44s best guess right %.1f%% | %s" % (tag, r1, " || ".join(s)), flush=True)
print("== albums: named(wrong) of the unclear faces, one bar for all")
for f in next(iter(FE.values())): report(f, run(f))
B = "pmean mirror"; J_ = "pmean moved, mirror"
for f in (B, J_):
    print("== with", f)
    for c in (-.01, -.02, -.03, -.04, -.06): report("clarity %g" % c, run(f, ln=c))
    for lam in (400., 1000.): report("white %g" % lam, run(f, how="white", lam=lam)); report("white %g, clarity -.03" % lam, run(f, how="white", lam=lam, ln=-.03))
    for le in (.2, .35, .7, 1.): report("lead %g, clarity -.03" % le, run(f, ln=-.03, le=le))
    for p, m in ((.05, 3), (.05, 2), (.03, 5), (.2, 3), (.1, 5)): report("closest %g least %d, clarity -.03" % (p, m), run(f, ln=-.03, part=p, least=m))
    for p in (.45, .55, .65): report("alike speak together %g, clarity -.03" % p, run(f, ln=-.03, pile=p))
    for a, q in ((1, .55), (1, .62), (1, .7), (3, .55), (3, .62), (6, .55)): report("examples x%d from %g, clarity -.03" % (a, q), run(f, ln=-.03, again=a, sure=q))
    report("all: white 400, x3 .6, clarity -.03", run(f, how="white", lam=400., ln=-.03, again=3, sure=.6)); report("all: white 1000, x3 .6, together .55", run(f, how="white", lam=1000., ln=-.03, again=3, sure=.6, pile=.55)); report("all but white: x3 .6, together .55", run(f, ln=-.03, again=3, sure=.6, pile=.55)); report("x3 .6, hours +.03", run(f, ln=-.03, again=3, sure=.6, ctx=.03))
    for m in (5, 10, 20): report("%d each: now" % m, run(f, m, ln=-.03)); report("%d each: x3 .6" % m, run(f, m, ln=-.03, again=3, sure=.6))
