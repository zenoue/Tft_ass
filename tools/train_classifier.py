#!/usr/bin/env python3
"""Train the small on-device unit classifier and export it for the TFT app (LiteRT / TFLite).

Dataset layout (one folder per label, made with tools/dataset.py):
  dataset/empty/*.jpg
  dataset/Ahri/*.jpg            # or with star level: dataset/Ahri_2/*.jpg
  ...
"empty" is required: it is how the app knows a hex / bench slot has no unit.

  pip install tensorflow pillow
  python3 tools/train_classifier.py dataset out/           # -> out/unit.tflite, out/labels.txt

Model contract (must match UnitClassifier.kt): input float32 [1, S, S, 3] RGB raw 0..255,
output float32 [1, N] softmax in labels.txt order. Backbone: MobileNetV3-Small (ImageNet
weights, ~1 M params), float16 weights -> a ~2 MB file, a few ms per slot on a phone NPU/CPU.
"""
import argparse
import hashlib
import os
import sys


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("dataset")
    ap.add_argument("out")
    ap.add_argument("--size", type=int, default=96, help="input size in pixels (default 96)")
    ap.add_argument("--epochs", type=int, default=25)
    ap.add_argument("--fine-tune-epochs", type=int, default=10)
    ap.add_argument("--batch", type=int, default=32)
    ap.add_argument("--no-pretrained", action="store_true", help="do not download ImageNet weights")
    a = ap.parse_args()

    import tensorflow as tf

    labels = sorted(d for d in os.listdir(a.dataset) if os.path.isdir(os.path.join(a.dataset, d)))
    if "empty" not in labels:
        sys.exit("dataset must contain an 'empty' folder")
    if len(labels) < 2:
        sys.exit("need at least two labels")
    counts = {l: len(os.listdir(os.path.join(a.dataset, l))) for l in labels}
    print("labels:", ", ".join(f"{l}({n})" for l, n in counts.items()))

    common = dict(directory=a.dataset, labels="inferred", label_mode="int", class_names=labels,
                  image_size=(a.size, a.size), batch_size=a.batch, seed=1337, validation_split=0.15)
    train = tf.keras.utils.image_dataset_from_directory(subset="training", **common)
    val = tf.keras.utils.image_dataset_from_directory(subset="validation", **common)

    # Class weights: real games give far more "empty" crops than any single unit.
    total = sum(counts.values())
    class_weight = {i: total / (len(labels) * max(1, counts[l])) for i, l in enumerate(labels)}

    augment = tf.keras.Sequential([
        tf.keras.layers.RandomFlip("horizontal"),
        tf.keras.layers.RandomTranslation(0.08, 0.08),
        tf.keras.layers.RandomZoom(0.12),
        tf.keras.layers.RandomBrightness(0.2, value_range=(0, 255)),
        tf.keras.layers.RandomContrast(0.2),
    ], name="augment")

    base = tf.keras.applications.MobileNetV3Small(
        input_shape=(a.size, a.size, 3), include_top=False, pooling="avg",
        weights=None if a.no_pretrained else "imagenet", include_preprocessing=True,  # takes raw 0..255
        minimalistic=True,
    )
    base.trainable = False
    inp = tf.keras.Input((a.size, a.size, 3), name="crop_rgb_0_255")
    x = augment(inp)
    x = base(x, training=False)
    x = tf.keras.layers.Dropout(0.25)(x)
    out = tf.keras.layers.Dense(len(labels), activation="softmax", name="probs")(x)
    model = tf.keras.Model(inp, out)

    model.compile(tf.keras.optimizers.Adam(1e-3), "sparse_categorical_crossentropy", metrics=["accuracy"])
    model.fit(train, validation_data=val, epochs=a.epochs, class_weight=class_weight, verbose=2)

    if a.fine_tune_epochs > 0:
        base.trainable = True
        # Keep BatchNorm statistics frozen: small datasets otherwise wreck them during fine-tuning.
        for layer in base.layers:
            if isinstance(layer, tf.keras.layers.BatchNormalization):
                layer.trainable = False
        model.compile(tf.keras.optimizers.Adam(1e-4), "sparse_categorical_crossentropy", metrics=["accuracy"])
        model.fit(train, validation_data=val, epochs=a.fine_tune_epochs, class_weight=class_weight, verbose=2)

    loss, acc = model.evaluate(val, verbose=0)
    print(f"validation accuracy: {acc:.3f}")

    # Inference graph without augmentation layers.
    infer_in = tf.keras.Input((a.size, a.size, 3), batch_size=1, name="crop_rgb_0_255")
    y = base(infer_in, training=False)
    y = model.get_layer("probs")(y)
    infer = tf.keras.Model(infer_in, y)

    conv = tf.lite.TFLiteConverter.from_keras_model(infer)
    conv.optimizations = [tf.lite.Optimize.DEFAULT]
    conv.target_spec.supported_types = [tf.float16]
    tflite = conv.convert()

    os.makedirs(a.out, exist_ok=True)
    mpath = os.path.join(a.out, "unit.tflite")
    lpath = os.path.join(a.out, "labels.txt")
    with open(mpath, "wb") as f:
        f.write(tflite)
    with open(lpath, "w") as f:
        f.write("\n".join(labels) + "\n")

    def sha(p):
        return hashlib.sha256(open(p, "rb").read()).hexdigest()

    print(f"{mpath}  {len(tflite) / 1e6:.2f} MB  sha256 {sha(mpath)}")
    print(f"{lpath}  {len(labels)} labels  sha256 {sha(lpath)}")
    print("Install: commit both files, then\n  python3 tools/tft_bridge.py install-model <raw URL of unit.tflite> "
          f"{sha(mpath)} <raw URL of labels.txt> {sha(lpath)} v-acc{acc:.2f}")


if __name__ == "__main__":
    main()
