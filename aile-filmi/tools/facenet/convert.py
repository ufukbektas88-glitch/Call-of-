"""
Yüz imzası modelini TFLite'a çevirir.

Kaynak: npm paketi @vladmandic/face-api (MIT) içindeki model/face_recognition_model*
(dlib'in yüz tanıma ResNet'i, CC0). Ağırlıklar uint8 nicemlenmiştir: değer = q * scale + min.

    npm pack @vladmandic/face-api@1.7.15 && tar xzf vladmandic-face-api-1.7.15.tgz
    pip install tensorflow-cpu==2.20.0
    python convert.py package/model ../../app/src/main/assets/models/facenet.tflite

Girdi: [1,150,150,3] RGB 0..255 (dlib hizalı çip). Çıktı: [1,128] imza.
Ölçek katmanları evrişimlere katlanır; float16 ağırlıklı model yazılır (ayrıca _f32 sürümü).
"""
import json, sys, numpy as np
MODEL = sys.argv[1]  # dir with face_recognition_model*
OUT = sys.argv[2]

def load():
    m = json.load(open(f"{MODEL}/face_recognition_model-weights_manifest.json"))
    buf = open(f"{MODEL}/face_recognition_model.bin", "rb").read()
    off = 0; w = {}
    for spec in m[0]["weights"]:
        n = int(np.prod(spec["shape"]))
        q = spec.get("quantization")
        if q:
            assert q["dtype"] == "uint8"
            a = np.frombuffer(buf, np.uint8, n, off).astype(np.float32) * q["scale"] + q["min"]
            off += n
        else:
            a = np.frombuffer(buf, np.float32, n, off).copy(); off += 4 * n
        w[spec["name"]] = a.reshape(spec["shape"])
    assert off == len(buf), (off, len(buf))
    return w

W = load()

def folded(prefix):
    f = W[prefix + "/conv/filters"]; b = W[prefix + "/conv/bias"]
    s = W[prefix + "/scale/weights"]; t = W[prefix + "/scale/biases"]
    return (f * s).astype(np.float32), (b * s + t).astype(np.float32)

import tensorflow as tf

def conv(x, p, stride, relu, pad):
    f, b = folded(p)
    y = tf.nn.conv2d(x, tf.constant(f), stride, pad) + tf.constant(b)
    return tf.nn.relu(y) if relu else y

def residual(x, p):
    y = conv(x, p + "/conv1", 1, True, "SAME")
    y = conv(y, p + "/conv2", 1, False, "SAME")
    return tf.nn.relu(y + x)

def residual_down(x, p):
    y = conv(x, p + "/conv1", 2, True, "VALID")
    y = conv(y, p + "/conv2", 1, False, "SAME")
    pooled = tf.nn.avg_pool2d(x, 2, 2, "VALID")
    if pooled.shape[1] != y.shape[1] or pooled.shape[2] != y.shape[2]:
        y = tf.pad(y, [[0, 0], [0, 1], [0, 1], [0, 0]])
    if pooled.shape[3] != y.shape[3]:
        pooled = tf.pad(pooled, [[0, 0], [0, 0], [0, 0], [0, y.shape[3] - pooled.shape[3]]])
    return tf.nn.relu(pooled + y)

MEAN = np.array([122.782, 117.001, 104.298], np.float32)

@tf.function(input_signature=[tf.TensorSpec([1, 150, 150, 3], tf.float32)])
def net(rgb255):
    x = (rgb255 - MEAN) / 255.0
    x = conv(x, "conv32_down", 2, True, "VALID")
    x = tf.nn.max_pool2d(x, 3, 2, "VALID")
    for p in ["conv32_1", "conv32_2", "conv32_3"]: x = residual(x, p)
    x = residual_down(x, "conv64_down")
    for p in ["conv64_1", "conv64_2", "conv64_3"]: x = residual(x, p)
    x = residual_down(x, "conv128_down")
    for p in ["conv128_1", "conv128_2"]: x = residual(x, p)
    x = residual_down(x, "conv256_down")
    for p in ["conv256_1", "conv256_2"]: x = residual(x, p)
    x = residual_down(x, "conv256_down_out")
    g = tf.reduce_mean(x, axis=[1, 2])
    return tf.matmul(g, tf.constant(W["fc"]))

if __name__ == "__main__":
    conv_ = tf.lite.TFLiteConverter.from_concrete_functions([net.get_concrete_function()], net)
    conv_.optimizations = [tf.lite.Optimize.DEFAULT]
    conv_.target_spec.supported_types = [tf.float16]
    open(OUT, "wb").write(conv_.convert())
    full = tf.lite.TFLiteConverter.from_concrete_functions([net.get_concrete_function()], net).convert()
    open(OUT.replace(".tflite", "_f32.tflite"), "wb").write(full)
    # Deterministic test input -> reference output
    rng = np.random.default_rng(1)
    x = rng.uniform(0, 255, (1, 150, 150, 3)).astype(np.float32)
    np.save(OUT + ".in.npy", x)
    np.save(OUT + ".tf.npy", net(x).numpy())
    print("ok", len(full))
