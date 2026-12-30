"""embed.py SET MODEL SIZE OUT.npy"""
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
E = []; t = time.time()
with torch.inference_mode():
    for k in range(0, len(files), 16):
        x = np.stack([((np.asarray(Image.open(f"{D}/img/{f}").convert("RGB").resize((size, size), Image.BILINEAR), np.float32) / 255 - mean) / std).transpose(2, 0, 1) for f in files[k:k + 16]])
        E.append(run(x))
E = np.concatenate(E); E /= np.linalg.norm(E, axis=1, keepdims=True); np.save(out, E.astype("float32")); print(model, size, E.shape, f"{(time.time() - t) / len(files) * 1000:.0f} ms/picture")
