#!/usr/bin/env python3
"""Labelling helpers for the slot crops pulled with `tft_bridge.py crops DIR`.

  dataset.py sheet DIR sheet.png         # numbered contact sheet of all crops in DIR (easy to look at)
  dataset.py template DIR labels.csv     # CSV "file,label" with one row per crop, label left blank
  dataset.py apply labels.csv dataset/   # copy each crop into dataset/<label>/ (blank / "skip" rows ignored)
  dataset.py stats dataset/              # images per label

Labels: "empty" for a slot with no unit, otherwise the unit name (e.g. "Ahri"), optionally with the
star level as a suffix ("Ahri_2"). Use exactly the same spelling every time.
Needs Pillow for `sheet` (pip install pillow); the other commands use the standard library only.
"""
import csv
import os
import shutil
import sys


def crops(d):
    return sorted(f for f in os.listdir(d) if f.lower().endswith((".jpg", ".jpeg", ".png")))


def sheet(d, out, cols=8, cell=128):
    from PIL import Image, ImageDraw
    files = crops(d)
    if not files:
        sys.exit("no crops")
    rows = (len(files) + cols - 1) // cols
    img = Image.new("RGB", (cols * cell, rows * (cell + 16)), (20, 20, 20))
    draw = ImageDraw.Draw(img)
    for i, f in enumerate(files):
        im = Image.open(os.path.join(d, f)).convert("RGB")
        im.thumbnail((cell, cell))
        x, y = (i % cols) * cell, (i // cols) * (cell + 16)
        img.paste(im, (x, y))
        slot = os.path.splitext(f)[0].split("_")[-1]
        draw.text((x + 2, y + cell + 2), f"{i}:{slot}", fill=(230, 200, 120))
    img.save(out)
    print(f"{out}: {len(files)} crops, {cols} per row")
    for i, f in enumerate(files):
        print(i, f)


def template(d, out):
    with open(out, "w", newline="") as fh:
        w = csv.writer(fh)
        w.writerow(["file", "label"])
        for f in crops(d):
            w.writerow([os.path.join(d, f), ""])
    print(out)


def apply(csv_path, dataset):
    n = 0
    with open(csv_path) as fh:
        for row in csv.DictReader(fh):
            label = (row.get("label") or "").strip()
            if not label or label == "skip":
                continue
            dst = os.path.join(dataset, label)
            os.makedirs(dst, exist_ok=True)
            shutil.copy2(row["file"], os.path.join(dst, os.path.basename(row["file"])))
            n += 1
    print(f"{n} crops copied into {dataset}")


def stats(dataset):
    for l in sorted(os.listdir(dataset)):
        p = os.path.join(dataset, l)
        if os.path.isdir(p):
            print(f"{len(os.listdir(p)):5d}  {l}")


if __name__ == "__main__":
    a = sys.argv[1:]
    cmds = {"sheet": (sheet, 2), "template": (template, 2), "apply": (apply, 2), "stats": (stats, 1)}
    if not a or a[0] not in cmds or len(a) - 1 < cmds[a[0]][1]:
        print(__doc__)
        sys.exit(0 if not a else 1)
    cmds[a[0]][0](*a[1:])
