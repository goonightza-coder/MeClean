"""Edited copies of a photo, the way phones, chat apps and photo editors make them."""
import io, random
import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont, ImageOps

def fit(im, side):
    s = side / max(im.size)
    return im.resize((max(1, round(im.width * s)), max(1, round(im.height * s))), Image.LANCZOS) if s < 1 else im

def jpeg(im, q):
    b = io.BytesIO(); im.convert("RGB").save(b, "JPEG", quality=q); return Image.open(io.BytesIO(b.getvalue())).convert("RGB")

def curve(im, pts, gains=(1, 1, 1), sat=1.0):
    x, y = zip(*pts); lut = np.interp(np.arange(256), x, y)
    a = lut[np.asarray(im)] * np.array(gains)
    return ImageEnhance.Color(Image.fromarray(a.clip(0, 255).astype("uint8"))).enhance(sat)

def warm(im, r): return curve(im, [(0, 15), (128, 145), (255, 250)], (1.12, 1.0, 0.75), 1.2)
def cool(im, r): return curve(im, [(0, 10), (128, 120), (255, 255)], (0.78, 0.98, 1.2), 0.9)
def bw(im, r): return ImageOps.autocontrast(im.convert("L"), cutoff=2).convert("RGB")
def sepia(im, r): return ImageOps.colorize(im.convert("L"), (40, 20, 5), (255, 235, 190))
def fade(im, r): return curve(im, [(0, 85), (128, 150), (255, 225)], (1.03, 1, 0.98), 0.6)
def contrast(im, r): return curve(im, [(0, 0), (60, 8), (128, 130), (195, 247), (255, 255)], (1, 1, 1), 1.6)
def dark(im, r): return curve(im, [(0, 0), (128, 45), (255, 150)])
def bright(im, r): return curve(im, [(0, 30), (100, 190), (255, 255)])
def hdr(im, r):
    a = np.asarray(im).astype("float32"); l = a.mean(2)
    m = np.asarray(Image.fromarray(l.astype("uint8")).filter(ImageFilter.GaussianBlur(max(im.size) / 25))).astype("float32")
    n = (l - m) * 1.8 + 110 + (m - 128) * 0.35
    return ImageEnhance.Color(Image.fromarray((a * (n / (l + 1))[..., None]).clip(0, 255).astype("uint8"))).enhance(1.4)
def hue(im, r):
    h, s, v = im.convert("HSV").split(); return Image.merge("HSV", (h.point(lambda x: (x + 40) % 256), s, v)).convert("RGB")
def duotone(im, r): return ImageOps.colorize(im.convert("L"), (25, 10, 90), (255, 190, 120))

def crop(im, keep, r):
    w, h = im.size; k = keep ** 0.5; cw, ch = int(w * k), int(h * k)
    x, y = r.randint(0, w - cw), r.randint(0, h - ch); return im.crop((x, y, x + cw, y + ch))
def crop80(im, r): return crop(im, 0.8, r)
def crop50(im, r): return crop(im, 0.5, r)
def crop30(im, r): return crop(im, 0.3, r)
def square(im, r):
    s = min(im.size); x, y = (im.width - s) // 2, (im.height - s) // 2; return im.crop((x, y, x + s, y + s))

FONT = ImageFont.truetype("DejaVuSans-Bold.ttf", 80) if True else None
def font(px): return FONT.font_variant(size=max(10, int(px)))
def caption(im, r):
    im = im.copy(); d = ImageDraw.Draw(im); w, h = im.size
    d.text((w * 0.06, h * r.uniform(0.05, 0.75)), "Good morning\nhave a nice day", font=font(w * 0.09), fill=(255, 255, 255), stroke_width=int(w * 0.006), stroke_fill=(200, 30, 60)); return im
def stickers(im, r):
    im = im.copy(); d = ImageDraw.Draw(im); w, h = im.size
    for _ in range(4):
        s = r.uniform(0.12, 0.25) * w; x, y = r.uniform(0, w - s), r.uniform(0, h - s)
        d.ellipse((x, y, x + s, y + s), fill=(255, 205, 50), outline=(90, 60, 0), width=int(s * 0.04))
        d.ellipse((x + s * .25, y + s * .3, x + s * .37, y + s * .45), fill=(60, 40, 0)); d.ellipse((x + s * .63, y + s * .3, x + s * .75, y + s * .45), fill=(60, 40, 0))
        d.arc((x + s * .2, y + s * .3, x + s * .8, y + s * .8), 20, 160, fill=(60, 40, 0), width=int(s * .05))
    return im
def frame(im, r): return ImageOps.expand(im, int(max(im.size) * 0.08), (250, 250, 250))
def story(im, r):
    bg = im.resize((1080, 1920)).filter(ImageFilter.GaussianBlur(40)); f = fit(im, 1000 if im.width >= im.height else 1400); f = f.rotate(r.uniform(-6, 6), expand=True, resample=Image.BICUBIC, fillcolor=None)
    m = Image.new("L", fit(im, 1000 if im.width >= im.height else 1400).size, 255).rotate(0)
    g = fit(im, 1000 if im.width >= im.height else 1400); a = r.uniform(-6, 6)
    bg.paste(g.rotate(a, expand=True, resample=Image.BICUBIC), ((1080 - g.width) // 2, (1920 - g.height) // 2), Image.new("L", g.size, 255).rotate(a, expand=True)); return caption(bg, r)
def screenshot(im, r):
    s = Image.new("RGB", (1080, 2400), (0, 0, 0)); g = im.resize((1080, round(im.height * 1080 / im.width)), Image.LANCZOS)
    if g.height > 2100: g = im.resize((round(im.width * 2100 / im.height), 2100), Image.LANCZOS)
    s.paste(g, ((1080 - g.width) // 2, (2400 - g.height) // 2)); d = ImageDraw.Draw(s)
    d.text((60, 30), "9:41", font=font(42), fill="white"); d.text((800, 30), "5G  87%", font=font(42), fill="white")
    for i, t in enumerate(("Share", "Edit", "Lens", "Delete")): d.text((90 + i * 250, 2290), t, font=font(38), fill="white")
    return s
def beauty(im, r): return ImageEnhance.Brightness(im.filter(ImageFilter.GaussianBlur(max(im.size) / 450))).enhance(1.15)
def chat(im, r): return jpeg(fit(im, 1024), 45)
def tiny(im, r): return jpeg(fit(im, 320), 50)
def tilt(im, r):
    a = r.choice([-1, 1]) * r.uniform(3, 9); w, h = im.size; o = im.rotate(a, resample=Image.BICUBIC); k = 0.12; return o.crop((int(w * k), int(h * k), int(w * (1 - k)), int(h * (1 - k))))
def turned(im, r): return im.transpose(Image.ROTATE_90)
def mirror(im, r): return ImageOps.mirror(im)
def combo(im, r): return jpeg(fit(r.choice([warm, cool, bw, contrast, fade])(crop(im, 0.65, r), r), 1024), 60)
def combo2(im, r): return caption(r.choice([warm, sepia, hdr, bright])(ImageOps.mirror(im) if r.random() < .3 else crop(im, .8, r), r), r)

TONE = [warm, cool, bw, sepia, fade, contrast, dark, bright, hdr, hue, duotone]
SHAPE = [crop80, crop50, crop30, square, tilt, turned, mirror]
OVER = [caption, stickers, frame, story, screenshot]
OTHER = [beauty, chat, tiny, combo, combo2]
ALL = TONE + SHAPE + OVER + OTHER

def make(im, f, seed): return jpeg(f(im.convert("RGB"), random.Random(seed)), 88)
