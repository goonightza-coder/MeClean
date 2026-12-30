# Photo tools

Not part of the app. `.github/workflows/photo-model.yml` runs them on pushes to the branch `photo-model`; `photo-convert.yml` makes `photo_copy.tflite`.

1. `build.py`, `edits.py`: public research photos (INRIA Copydays and Holidays, Gallagher family album, COCO) and 28 kinds of edited copies. Only used to measure on the build machine; no picture is in the app or in this repository.
2. `embed.py`, `report.py`, `MeasureCopy.kt`: which model proposes the copies, and what the app's own `CopyMatch` says.
3. `convert.py`: SSCD (Meta, MIT) -> TensorFlow Lite, 16 bit.
4. `emulator.py`: installs 1.10 and then the new version on an Android 15 emulator and compares the results of a scan with the truth.

Results for 1.11 (December 2026), 5,829 edited copies among 3,779 photos: 1.10 found 52.7 %, 1.11 finds 95.9 %. Of 19,003 look-alike pairs of different photos 77 pass, 73 of them buildings and landscapes photographed twice from one spot. The ISC21 winner was not better than SSCD and is bigger. On the emulator 80 of 90 copies are grouped with their original (1.10: 31); stories with a blurred background mostly stay out, because they cannot be told from a photo that was cropped.

Slips: one digit changed, 156 pairs, all told apart (`TextCompare`).
