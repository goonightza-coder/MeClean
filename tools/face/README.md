# Face tools

Not part of the app. The workflow `.github/workflows/face-model.yml` runs them on pushes to the branch `face-model`:

1. `convert.py`: OpenCV Zoo models (YuNet, SFace) -> TensorFlow Lite, compared with the originals.
2. `evaluate.py`: finds and reads the faces of LFW (public photos of public figures; not stored here).
3. `Measure.kt`: runs the app's own `PeopleClusterer` on them.
4. `emulator.py`: installs the app on an Android 15 emulator with a made-up album and uses every screen.

Results with the settings in the app (December 2026):

| Test | Joined pairs that are right | Right pairs that are joined |
|---|---|---|
| LFW, 13,233 faces, 5,749 people | 99.8 % | 99.7 % |
| Album of 1,865 faces: 85 people with 3+ photos, 600 strangers | 99.99 % | 98.8 % |
| Same album, a quarter of the faces tiny or shaken | 99.99 % | 97.7 % |
| Same, if such faces were allowed to start people | 99.9 % | 78 % |

LFW shows adults, mostly from the front, and few Asian faces. Family albums (children, siblings, side views) are harder.
