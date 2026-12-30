"""embed.py SET MODEL SIZE OUT.npy [trim]"""
import sys, time, numpy as np, torch, os
from PIL import Image
D, model, size, out = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
torch.set_num_threads(4); files = [l.split("\t")[0] for l in open(D + "/list.tsv").read().split("\n")]
IM = np.array([.485, .456, .406], np.float32), np.array([.229, .224, .225], np.float32)
def fetch(u):
    f = "/tmp/" + os.path.basename(u)
    if not os.path.exists(f): torch.hub.download_url_to_file(u, f, progress=False)
    return f
if model.startswith("sscd"):
    net = torch.jit.load(fetch(f"https://dl.fbaipublicfiles.com/sscd-copy-detection/{model}.torchscript.pt")).eval(); mean, std = IM; run = lambda x: net(torch.from_numpy(x)).numpy()
elif model == "isc":
    from isc_feature_extractor import create_model
    net, pre = create_model(weight_name="isc_ft_v107", device="cpu"); print(pre); n = pre.transforms[-1]; mean, std = np.array(n.mean, np.float32), np.array(n.std, np.float32); net.eval(); run = lambda x: net(torch.from_numpy(x)).numpy()
else:
    from ai_edge_litert.interpreter import Interpreter
    it = Interpreter(model, num_threads=4); it.allocate_tensors(); i, o = it.get_input_details()[0], it.get_output_details()[0]; mean = std = np.array([.5] * 3, np.float32)
    def run(x):
        r = []
        for v in x: it.set_tensor(i["index"], v.transpose(1, 2, 0)[None]); it.invoke(); r.append(it.get_tensor(o["index"]).reshape(-1).copy())
        return np.stack(r)
TRIM = len(sys.argv) > 5
def trim(im):
    """Without the plain bars of a screenshot or frame. The same as PhotoTrim.kt."""
    s = 128 / max(im.size); w, h = max(8, round(im.width * s)), max(8, round(im.height * s)); a = np.asarray(im.convert("L").resize((w, h), Image.BILINEAR)).astype(int)
    edge = np.concatenate([a[0], a[-1], a[:, 0], a[:, -1]]); c = int(np.argmax(np.convolve(np.bincount(edge, minlength=256), np.ones(9), "same")))
    p = np.abs(a - c) <= 10
    if p.mean() < .08: return im
    def run(v, gap):
        best = (0, 0); st = None; miss = 0
        for i, x in enumerate(list(v) + [False] * (gap + 1)):
            if x:
                if st is None: st = i
                last = i; miss = 0
            elif st is not None:
                miss += 1
                if miss > gap:
                    if last + 1 - st > best[1] - best[0]: best = (st, last + 1)
                    st = None
        return best
    y0, y1 = run(p.mean(1) < .75, 1); 
    if y1 - y0 < 8: return im
    x0, x1 = run(p[y0:y1].mean(0) < .75, 1)
    if x1 - x0 < 8 or (y1 - y0) * (x1 - x0) < .12 * w * h or p[y0:y1, x0:x1].mean() > .3: return im
    return im.crop((round(x0 / w * im.width), round(y0 / h * im.height), round(x1 / w * im.width), round(y1 / h * im.height)))
E = []; t = time.time()
with torch.inference_mode():
    for k in range(0, len(files), 16):
        x = np.stack([((np.asarray((trim if TRIM else (lambda i: i))(Image.open(f"{D}/img/{f}").convert("RGB")).resize((size, size), Image.BILINEAR), np.float32) / 255 - mean) / std).transpose(2, 0, 1) for f in files[k:k + 16]])
        E.append(run(x))
E = np.concatenate(E); E /= np.linalg.norm(E, axis=1, keepdims=True); np.save(out, E.astype("float32")); print(model, size, E.shape, f"{(time.time() - t) / len(files) * 1000:.0f} ms/picture")
