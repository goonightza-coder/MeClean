"""build.py OUT: photos, edited copies and photos that only look alike -> OUT/img/*.jpg + OUT/list.tsv
tsv: file, set, group (same photo), scene (same place or moment), edit
"""
import glob, os, random, re, sys, tarfile, urllib.request, urllib.parse, zipfile, io
import concurrent.futures as cf
from PIL import Image, ImageOps
sys.path.insert(0, os.path.dirname(__file__)); import edits
OUT = sys.argv[1]; os.makedirs(OUT + "/img", exist_ok=True); T = "/tmp/src"; os.makedirs(T, exist_ok=True)
FB = "https://dl.fbaipublicfiles.com/vissl/datasets/"
def get(u, f):
    if not os.path.exists(f): open(f, "wb").write(urllib.request.urlopen(u, timeout=300).read())
    return f
rows = []
def save(im, name): edits.fit(im.convert("RGB"), 640).save(f"{OUT}/img/{name}.jpg", quality=93); return name + ".jpg"
base = []   # (path or image, set, group, scene)
for part in ("original", "strong"):
    tarfile.open(get(FB + f"copydays_{part}.tar.gz", f"{T}/{part}.tgz")).extractall(f"{T}/{part}", filter="data")
    for f in sorted(glob.glob(f"{T}/{part}/**/*.jpg", recursive=True)):
        g = "cd" + str(int(re.sub(r"\D", "", os.path.basename(f))) // 100)
        if part == "original": base.append((f, "copydays", g, g))
        else: rows.append((save(Image.open(f), "s_" + os.path.basename(f)[:-4]), "strong", g, g, "strong"))
print("copydays", len(base), "strong", len(rows))
# family album: many shots of the same moment
os.makedirs(T + "/g", exist_ok=True); U = "http://chenlab.ece.cornell.edu/people/Andy/GallagherDataset.html"
t = urllib.request.urlopen(U, timeout=60).read().decode("latin1"); urls = []
for u in sorted(set(re.findall(r'(?:href|src)="?([^" >]+\.txt)', t, re.I))):
    x = urllib.request.urlopen(urllib.parse.urljoin(U, u), timeout=60).read().decode("latin1")
    if "http" in x: urls = [l for l in x.split() if l.lower().endswith(".jpg")] or urls
def g1(u):
    try: return get(u, T + "/g/" + os.path.basename(u))
    except Exception as e: return None
with cf.ThreadPoolExecutor(4) as p: fam = [f for f in p.map(g1, urls) if f]
fam.sort(); lib = [(f, "family", "fa" + os.path.basename(f), "fa") for f in fam]; print("family", len(fam))
from datasets import load_dataset, Image as DI
ds = load_dataset("galilai-group/INRIA-holidays"); print(ds)
n = 0
for sp in ds:
    d = ds[sp]; print(sp, d.features); ic = [k for k, v in d.features.items() if isinstance(v, DI)][0]
    for r in d:
        im = r[ic]; meta = {k: v for k, v in r.items() if k != ic}
        if n < 3: print(meta)
        nm = next((str(v) for v in meta.values() if re.search(r"\d{6}", str(v))), None)
        sc = "ho" + (re.search(r"\d{6}", nm).group()[:4] if nm else str(meta.get("label", meta.get("group", n))))
        f = f"{T}/h{n}.jpg"; edits.fit(im.convert("RGB"), 1600).save(f, quality=93); lib.append((f, "holidays", f"h{n}", sc)); n += 1
print("holidays", n, "scenes", len({x[3] for x in lib if x[1] == "holidays"}))
z = zipfile.ZipFile(get("http://images.cocodataset.org/zips/val2017.zip", T + "/coco.zip"))
for i, nm in enumerate([x for x in sorted(z.namelist()) if x.endswith(".jpg")][:1200]):
    f = f"{T}/c{i}.jpg"; open(f, "wb").write(z.read(nm)); lib.append((f, "coco", f"co{i}", f"co{i}"))
rnd = random.Random(5); hol = {}
for x in lib:
    if x[1] == "holidays": hol.setdefault(x[3], x)
edited = set(id(x) for x in rnd.sample([x for x in lib if x[1] == "family"], 40) + rnd.sample(list(hol.values()), 40) + rnd.sample([x for x in lib if x[1] == "coco"], 40))
def work(a):
    k, (f, st, g, sc), ed = a; o = []
    im = ImageOps.exif_transpose(Image.open(f)).convert("RGB"); o.append((save(im, f"b{k}"), st, g, sc, ""))
    if ed: o += [(save(edits.make(edits.fit(im, 1600), e, k * 100 + i), f"b{k}_{e.__name__}"), st, g, sc, e.__name__) for i, e in enumerate(edits.ALL)]
    return o
jobs = [(k, x, True) for k, x in enumerate(base[:80])] + [(k + 80, x, False) for k, x in enumerate(base[80:])] + [(k + 1000, x, id(x) in edited) for k, x in enumerate(lib)]
with cf.ProcessPoolExecutor() as p:
    for o in p.map(work, jobs, chunksize=8): rows += o
open(OUT + "/list.tsv", "w").write("\n".join("\t".join(r) for r in rows)); print(len(rows), "pictures")
