"""report.py SET EMB_DIR WORK: which model finds the edited copies, and what the second look makes of it"""
import sys, glob, os, struct, subprocess, numpy as np
from PIL import Image
D, EM, W = sys.argv[1:4]; os.makedirs(W, exist_ok=True)
R = [l.split("\t") for l in open(D + "/list.tsv").read().split("\n")]; n = len(R)
st, gr, sc, ed = (np.array([r[k] for r in R]) for k in (1, 2, 3, 4))
lib = np.where(ed == "")[0]; q = np.where(ed != "")[0]; first = {}
for i in lib: first.setdefault(gr[i], i)
o = np.array([first[gr[i]] for i in q]); names = [x for x in dict.fromkeys(ed) if x]
E = {os.path.basename(f)[:-4]: np.load(f) for f in sorted(glob.glob(EM + "/*.npy"))}
print(n, "pictures,", len(lib), "in the album,", len(q), "edited copies")
cand = set(); posc = {}
for m, X in E.items():
    c = (X[q] * X[o]).sum(1); posc[m] = c; S = X[lib] @ X[lib].T; iu = np.triu_indices(len(lib), 1); s = S[iu]; diff = sc[lib][iu[0]] != sc[lib][iu[1]]
    line = []
    for per in (0.1, 1, 3, 10):
        t = np.sort(s)[-int(per * len(lib))]; line.append(f"{per}/pic t={t:.2f} found {np.mean(c >= t) * 100:.1f}%")
    print(f"{m:26s}", " | ".join(line))
    if "sscd_disc_mixup" in m or m.startswith("app"):
        np.fill_diagonal(S, -1); top = np.argsort(-S, 1)[:, :6]
        for a in range(len(lib)):
            for b in top[a]: cand.add((min(lib[a], lib[b]), max(lib[a], lib[b])))
for m in E: print(m, "mirrored copies: least similar 1 / 5 %", np.percentile(posc[m][ed[q] == "mirror"], [1, 5]).round(2))
print("found per edit at 3 candidates per picture"); 
T = {m: np.sort((E[m][lib] @ E[m][lib].T)[np.triu_indices(len(lib), 1)])[-3 * len(lib)] for m in E}
print(" " * 12, *[f"{m[-16:]:>17s}" for m in E])
for e in names: print(f"{e:12s}", *[f"{np.mean(posc[m][ed[q] == e] >= T[m]) * 100:17.0f}" for m in E])
# all pairs of the same scene are the hardest strangers
for s_ in set(sc[lib]):
    if s_ == "fa": continue
    x = [i for i in lib if sc[i] == s_]
    for i in range(len(x)):
        for j in range(i): cand.add((x[j], x[i]))
fa = [i for i in lib if sc[i] == "fa"]
for i in range(len(fa)):
    for j in range(max(0, i - 3), i): cand.add((fa[j], fa[i]))
cand = sorted((a, b) for a, b in cand if gr[a] != gr[b])
pairs = list(zip(o, q)) + cand
with open(W + "/pack.bin", "wb") as f:
    f.write(struct.pack(">i", n))
    for r in R:
        im = Image.open(f"{D}/img/{r[0]}").convert("L"); k = 512 / max(im.size); im = im.resize((round(im.width * k), round(im.height * k)), Image.BILINEAR) if k < 1 else im
        f.write(struct.pack(">ii", *im.size)); f.write(im.tobytes())
open(W + "/pairs.txt", "w").write("\n".join(f"{a} {b}" for a, b in pairs))
print(subprocess.run(["java", "-Xmx10g", "-cp", W + "/m.jar", "MeasureCopyKt", W + "/pack.bin", W + "/pairs.txt", W + "/out.txt"], capture_output=True, text=True))
M = np.loadtxt(W + "/out.txt"); np.save(W + "/out.npy", M); P, N = M[:len(q)], M[len(q):]; ca = np.array(cand)
old = P[:, 13] > 0; oldn = N[:, 13] > 0; mn = [m for m in E if m.startswith("mnv3")][0]; cn = (E[mn][ca[:, 0]] * E[mn][ca[:, 1]]).sum(1)
v110 = old | (posc[mn] >= .9); same = sc[ca[:, 0]] == sc[ca[:, 1]]
print(f"1.10: found {v110.mean() * 100:.1f}% (hash {old.mean() * 100:.1f}%); not-copies joined {np.sum(oldn | (cn >= .9))} of {len(ca)}, by hash {oldn.sum()}")
for wob in (.3, .35, .4, .5, 9.1):
    for ag in (.4, .5, .6, .7):
        f = lambda m: (m[:, 2] >= 12) & (m[:, 6] >= ag) & (m[:, 8] >= 10) & (m[:, 12] <= wob)
        x = f(N); print(f"wobble<={wob} agree>={ag}: found {f(P).mean() * 100:.1f}%  wrong {x.sum()}:", {k: int((x & (st[ca[:, 0]] == k)).sum()) for k in set(st)}, "another scene", int((x & ~same).sum()))
f = lambda m: m[:, 17] > 0
x = f(N); ap = [m for m in E if m.startswith("app")][0]; S = E[ap][lib] @ E[ap][lib].T; np.fill_diagonal(S, -1); tenth = np.maximum(np.sort(S, 1)[:, -10], .2); near = posc[ap] >= tenth[np.searchsorted(lib, o)]
print(f"THE APP: proposed {near.mean() * 100:.1f}%, confirmed {f(P).mean() * 100:.1f}%, both {(near & f(P)).mean() * 100:.1f}%, with what the hashes find {((near & f(P)) | old).mean() * 100:.1f}%; wrong {x.sum()} of {len(x)}:", {str(k): int((x & (st[ca[:, 0]] == k)).sum()) for k in set(st)}, "another scene", int((x & ~same).sum()))
print("edit         1.10  second look  inliers p10  agree p10/median  wobble median/p95")
for e in names: k = ed[q] == e; print(f"{e:12s} {v110[k].mean() * 100:4.0f} {f(P)[k].mean() * 100:6.0f} {np.percentile(P[k, 2], 10):8.0f} {np.percentile(P[k, 6], 10):8.2f} {np.median(P[k, 6]):.2f} {np.median(P[k, 12]):6.2f} {np.percentile(P[k, 12], 95):.2f}")
print("the rest of the bigger one is plain:", {e: round(float(P[ed[q] == e, 18].mean()), 2) for e in ("screenshot", "frame", "crop50", "crop30", "story", "strong")})
print("wrong ones: names, set, scenes, inliers pairs overlap cover agree middle blocks scale turn mirrored wobble hash spots")
k = np.where(f(N))[0]; k = k[np.argsort(-N[k, 6])]
for i in k[:12]: a, b = ca[i]; print(R[a][0], R[b][0], st[a], sc[a], sc[b], np.round(N[i, 2:], 2).tolist(), " ".join(f"{m[:8]}={float(E[m][a] @ E[m][b]):.2f}" for m in E))
