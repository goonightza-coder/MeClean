# Face tools

Not part of the app. `.github/workflows/face-model.yml` runs them on pushes to the branch `face-model`; `face-convert.yml` (by hand) makes the models.

1. `convert.py`: OpenCV Zoo models (YuNet, SFace) -> TensorFlow Lite, compared with the originals.
2. `evaluate.py`: finds and reads the faces of LFW (public photos of public figures).
3. `hard.py`, `facelib.py`: the same for people over many years (FG-NET), side views (CFP) and a real family album (Gallagher Collection).
4. `MeasureHard.kt`, `Measure.kt`: run the app's own `PeopleClusterer` on them, next to the one of version 1.7. `MeasureLeft.kt`: how many faces are left for the user, how fast that pile goes away, and how often a stranger gets a name.
5. `emulator.py`: installs the version before and the new version on an Android 15 emulator with a made-up album of LFW pictures and uses every screen.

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

## 1.9: faces that are left

Leftover faces are compared with the closest tenth (at least 3) of a person's pictures instead of the average of all; being ahead of the next person counts half on top. From 0.50 on they get the name, from 0.35 on the user is asked, the rest is put together with its like (0.36).

| Album | 1.8 left over | 1.9 left over | after the user confirmed every guess | named wrongly |
|---|---|---|---|---|
| Family | 12.0 % | 7.8 % | 4.1 % (26 taps) | 0.1 % |
| Family, half of the photos small or blurred | 12.8 % | 10.5 % | 5.3 % (26 taps) | 0.2 % |
| Half of the people are strangers, family / bad photos | 18.5 / 26.5 % | 20.2 / 30.6 % | 17.4 / 27.7 %, nearly all strangers, 4 of 5 of them in piles | 2.2 / 2.1 % |
| 40 friends and 1,500 strangers | 69.3 % | 69.0 % | 65.4 %, nearly all strangers | 0.8 % (1.8: 1.3 %) |

Guesses are right 79 to 96 % of the time in an ordinary album, but only 26 to 62 % where half of the people are strangers: that is why the user is asked. Unclear faces given to their person: family 45 % -> 72 %, parts 71 % -> 77 %, childhood 71 % -> 67 %, adults 67 % -> 64 % (stricter towards strangers). Clear faces are sorted as well as in 1.8; after 10 answers slightly less is found (family 99.0 -> 98.5 %).

Telling the app 5, 10 or 20 more faces of a person finds 0 to 3 % more of the unclear ones. Measured and left out: clothes (0 to 3 %), the mirror image (0 to 2 %), comparing with how alike a face is to everybody else (worse in a family).
