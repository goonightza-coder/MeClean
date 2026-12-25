"""Converts the two face models (OpenCV Zoo) to TFLite and checks them against the ONNX originals.

YuNet  face detector    MIT         https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet
SFace  face embedding   Apache-2.0  https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface
"""
import glob, os, shutil, subprocess, sys
import numpy as np, onnxruntime as ort, tensorflow as tf

src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
MODELS = {
    "face_yunet": f"{src}/models/face_detection_yunet/face_detection_yunet_2023mar.onnx",
    "face_sface": f"{src}/models/face_recognition_sface/face_recognition_sface_2021dec.onnx",
}
rng = np.random.default_rng(1)
# onnx2tf wants its sample pictures; any picture-like array will do (used only for its own checks)
os.makedirs("/tmp/work", exist_ok=True); os.chdir("/tmp/work")
np.save("calibration_image_sample_data_20x128x128x3_float32.npy", rng.random((20, 128, 128, 3), dtype=np.float32))

def run_tflite(path, x):
    it = tf.lite.Interpreter(path, num_threads=2)
    it.allocate_tensors()
    i = it.get_input_details()[0]
    it.set_tensor(i["index"], x.astype(np.float32))
    it.invoke()
    return [it.get_tensor(o["index"]) for o in it.get_output_details()], i, it.get_output_details()

for name, onnx in MODELS.items():
    s = ort.InferenceSession(onnx, providers=["CPUExecutionProvider"])
    print(name, "ONNX in", [(i.name, i.shape, i.type) for i in s.get_inputs()], "out", [(o.name, o.shape) for o in s.get_outputs()])
    d = f"/tmp/conv_{name}"
    shutil.rmtree(d, ignore_errors=True)
    r = subprocess.run(["onnx2tf", "-i", onnx, "-o", d, "-n", "-v", "error"] , capture_output=True, text=True)
    print(r.stdout[-1500:], r.stderr[-1500:])
    files = glob.glob(d + "/*.tflite")
    print({os.path.basename(f): os.path.getsize(f) for f in files})
    shape = [x if isinstance(x, int) else 1 for x in s.get_inputs()[0].shape]
    # smooth random picture, 0..255
    import cv2
    small = rng.integers(0, 256, (12, 12, 3), dtype=np.uint8)
    img = cv2.resize(small, (shape[3], shape[2]), interpolation=cv2.INTER_CUBIC).astype(np.float32)
    ref = s.run(None, {s.get_inputs()[0].name: img.transpose(2, 0, 1)[None]})
    for f in sorted(files):
        try:
            got, i, o = run_tflite(f, img[None])
        except Exception as e:
            print("  ", os.path.basename(f), "FAILED", str(e)[:200]); continue
        worst = 0
        for r_ in ref:
            c = [g for g in got if g.size == r_.size]
            worst = max(worst, min(float(np.abs(g.reshape(-1) - r_.reshape(-1)).max()) for g in c) if c else 9e9)
        print("  ", os.path.basename(f), "in", i["shape"], i["dtype"].__name__, "out", [(x["name"], list(x["shape"])) for x in o], "max abs diff", worst, "ref max", max(float(np.abs(r_).max()) for r_ in ref))
    f16 = [f for f in files if "float16" in f]
    shutil.copy(f16[0], f"{out}/{name}.tflite")
    f32 = [f for f in files if "float32" in f]
    shutil.copy(f32[0], f"{out}/{name}_f32.tflite")
    # dynamic range int8 from the saved model
    try:
        c = tf.lite.TFLiteConverter.from_saved_model(d)
        c.optimizations = [tf.lite.Optimize.DEFAULT]
        b = c.convert()
        open(f"{out}/{name}_dyn.tflite", "wb").write(b)
        got, i, o = run_tflite(f"{out}/{name}_dyn.tflite", img[None])
        print("   dyn", len(b), "in", i["shape"])
    except Exception as e:
        print("   dyn FAILED", str(e)[:300])
