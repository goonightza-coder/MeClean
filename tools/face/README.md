# Face tools

Not part of the app. `.github/workflows/face-model.yml` runs them on pushes to the branch `face-model`; `face-convert.yml` (by hand) makes the models.

1. `convert.py`: OpenCV Zoo models (YuNet, SFace) -> TensorFlow Lite, compared with the originals.
2. `evaluate.py`: finds and reads the faces of LFW (public photos of public figures).
3. `hard.py`, `facelib.py`: the same for people over many years (FG-NET), side views (CFP) and a real family album (Gallagher Collection).
4. `MeasureHard.kt`, `Measure.kt`: run the app's own `PeopleClusterer` on them, next to the one of version 1.7.
5. `emulator.py`: installs 1.7 and the new version on an Android 15 emulator with a made-up album of LFW pictures and uses every screen.

The picture sets are for research. They are used only to measure, on the build machine; no picture and nothing computed from them is in the app or in this repository.

Results (December 2026). "Right" = of the faces in a group, those of the same person. "Found" = of a person's faces, those in one group.

| Album | 1.7 right / found | 1.8 right / found | 1.8 after 10 answers |
|---|---|---|---|
| Family, 589 photos, small children | 99.7 / 92.3 | 99.6 / 95.4 | 99.6 / 99.0 |
| Parts of it, 60 to 200 photos | 99.2 / 93.8 | 99.3 / 96.2 | 99.1 / 97.8 |
| People from childhood on, with strangers | 99.0 / 86.2 | 99.1 / 90.9 | 99.1 / 93.5 |
| Adults, a quarter of the faces tiny or shaken | 99.8 / 98.0 | 99.9 / 98.2 | 99.9 / 98.8 |

Small, blurred or turned faces given to their person: family 25 % -> 45 %, parts 49 % -> 71 %, childhood 60 % -> 71 %, adults 61 % -> 67 %; practically all of them right.

Tried and left out because it did not help enough: clothes in photos of the same hour (3 to 6 % more unclear faces), averaging a face with its mirror image, joining clear mutual favourites below the bar.
