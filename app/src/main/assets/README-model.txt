Model: Google MediaPipe Image Embedder "MobileNet-V3 (small)", float32, 224x224 RGB in, 1024-D embedding out (file: mobilenet_v3_small.tflite).
License: provided by Google for the Apache-2.0 licensed MediaPipe Tasks (https://github.com/google-ai-edge/mediapipe); see https://ai.google.dev/edge/mediapipe/solutions/vision/image_embedder
Source: https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite
Why downloaded at build time: the APK is built by CI (GitHub Actions); scripts/fetch-model.sh fetches the model into this folder so the binary is not committed to git.
To disable: skip/remove the "Fetch AI model" CI step or delete mobilenet_v3_small.tflite; the app still works, the AI switch is just greyed out.
