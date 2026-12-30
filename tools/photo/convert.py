"""convert.py MODEL SIZE SET OUT: PyTorch -> TensorFlow Lite. Input 1 x SIZE x SIZE x 3 RGB -1..1, output the
normalised vector. The app uses f16: its TFLite 2.16.1 runs that with XNNPACK, but dyn 100 times slower
(6 s a picture on the emulator). Writes MODEL_SIZE_{f16,dyn,int8}.tflite (weights halved / 8 bit weights / all 8 bit).

sscd_disc_mixup  MIT, (c) Meta     https://github.com/facebookresearch/sscd-copy-detection
isc_ft_v107      MIT, (c) lyakaap  https://github.com/lyakaap/ISC21-Descriptor-Track-1st
"""
import glob, os, shutil, subprocess, sys
import numpy as np, torch
from PIL import Image
model, size, D, out = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
os.makedirs(out, exist_ok=True); out = os.path.abspath(out); D = os.path.abspath(D)
if model == "isc":
    from isc_feature_extractor import create_model
    net, pre = create_model(weight_name="isc_ft_v107", device="cpu"); n = pre.transforms[-1]; mean, std = list(n.mean), list(n.std)
else:
    f = "/tmp/sscd.pt"; torch.hub.download_url_to_file(f"https://dl.fbaipublicfiles.com/sscd-copy-detection/{model}.torchscript.pt", f, progress=False)
    net = torch.jit.load(f, map_location="cpu"); mean, std = [.485, .456, .406], [.229, .224, .225]
class Net(torch.nn.Module):
    def __init__(s):
        super().__init__(); s.net = net
        s.register_buffer("m", torch.tensor(mean).view(1, 3, 1, 1) * 255); s.register_buffer("d", torch.tensor(std).view(1, 3, 1, 1) * 255)
    def forward(s, x):
        y = s.net((x * 127.5 + 127.5 - s.m) / s.d); return y / torch.sqrt((y * y).sum(1, keepdim=True) + 1e-12)
w = Net().eval(); files = [l.split("\t")[0] for l in open(D + "/list.tsv").read().split("\n")]
rnd = np.random.default_rng(3); pick = rnd.permutation(len(files))
load = lambda i: np.asarray(Image.open(f"{D}/img/{files[i]}").convert("RGB").resize((size, size), Image.BILINEAR), np.float32) / 127.5 - 1
os.makedirs("/tmp/conv", exist_ok=True); os.chdir("/tmp/conv")
ex = torch.from_numpy(load(pick[0]).transpose(2, 0, 1)[None])
m2 = torch.jit.trace(w, ex)
torch.onnx.export(m2, ex, "m.onnx", input_names=["x"], output_names=["y"], opset_version=17, dynamo=False)
subprocess.run(["onnxsim", "m.onnx", "s.onnx"], check=False); src = "s.onnx" if os.path.exists("s.onnx") else "m.onnx"
np.save("calibration_image_sample_data_20x128x128x3_float32.npy", rnd.random((20, 128, 128, 3), dtype=np.float32))
shutil.rmtree("tf", ignore_errors=True)
r = subprocess.run(["onnx2tf", "-i", src, "-o", "tf", "-osd", "-v", "error"], capture_output=True, text=True); print(r.stdout[-1500:], r.stderr[-1500:])
import tensorflow as tf
def conv(kind):
    c = tf.lite.TFLiteConverter.from_saved_model("tf"); c.optimizations = [tf.lite.Optimize.DEFAULT]
    c._experimental_disable_per_channel_quantization_for_dense_layers = True  # the app's TFLite 2.16.1 does not know that
    if kind == "f16": c.target_spec.supported_types = [tf.float16]
    if kind == "int8":
        def rep():
            for i in pick[1:201]: yield [load(i)[None]]
        c.representative_dataset = rep; c.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8, tf.lite.OpsSet.TFLITE_BUILTINS]
    return c.convert()
with torch.inference_mode(): ref = [w(torch.from_numpy(load(i).transpose(2, 0, 1)[None])).numpy()[0] for i in pick[300:340]]
import time
for kind in ("f16", "dyn"):
    try: b = conv(kind)
    except Exception as e: print(kind, "FAILED", str(e)[:500]); continue
    p = f"{out}/{model}_{size}_{kind}.tflite"; open(p, "wb").write(b)
    it = tf.lite.Interpreter(p, num_threads=4); it.allocate_tensors(); i, o = it.get_input_details()[0], it.get_output_details()[0]; cs = []; t = time.time()
    for k, y in zip(pick[300:340], ref): it.set_tensor(i["index"], load(k)[None]); it.invoke(); v = it.get_tensor(o["index"])[0]; cs.append(float(v @ y / np.linalg.norm(v)))
    print(kind, len(b), i["shape"], i["dtype"].__name__, o["shape"], f"like the original: mean {np.mean(cs):.4f} worst {min(cs):.4f}, {(time.time() - t) / 40 * 1000:.0f} ms")
