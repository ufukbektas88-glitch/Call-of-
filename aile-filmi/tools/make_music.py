#!/usr/bin/env python3
"""Aile Filmi için özgün (sentezlenmiş) fon müziği üretir.

Dört ruh hâli: neseli, duygusal, huzurlu, nostaljik. Hepsi bu betikte kodla
üretilir; hiçbir kayıt/örnek (sample) kullanılmaz, bu yüzden telif sorunu yoktur.
Çıktı: app/src/main/assets/music/<ruh_hali>.m4a  (AAC, 44.1 kHz stereo)

Kullanım:  python3 tools/make_music.py [çıktı_klasörü]
Gereken:   numpy, scipy, ffmpeg
"""
import os
import subprocess
import sys
import tempfile
import wave

import numpy as np
from scipy import signal

SR = 48000
TARGET_SECONDS = 215


def hz(m):
    return 440.0 * 2 ** ((m - 69) / 12.0)


# --------------------------------------------------------------------------- araçlar
class Mix:
    def __init__(self, seconds):
        self.n = int(seconds * SR)
        self.L = np.zeros(self.n, np.float64)
        self.R = np.zeros(self.n, np.float64)

    def add(self, sig, t0, pan=0.0, gain=1.0):
        i = int(t0 * SR)
        if i >= self.n or i < 0:
            return
        j = min(self.n, i + len(sig))
        s = sig[: j - i] * gain
        a = (pan + 1) * np.pi / 4
        self.L[i:j] += s * np.cos(a)
        self.R[i:j] += s * np.sin(a)


def tvec(dur):
    n = int(dur * SR)
    return np.arange(n) / SR


def release(y, t, dur, rel=0.15):
    """Nota bırakıldıktan sonra yumuşak sönüm."""
    m = t > dur
    y = y.copy()
    y[m] *= np.exp(-(t[m] - dur) / rel)
    return y


def lowpass(x, fc, order=2):
    sos = signal.butter(order, fc, btype="low", fs=SR, output="sos")
    return signal.sosfilt(sos, x)


def highpass(x, fc, order=2):
    sos = signal.butter(order, fc, btype="high", fs=SR, output="sos")
    return signal.sosfilt(sos, x)


def bandpass(x, lo, hi, order=2):
    sos = signal.butter(order, [lo, hi], btype="band", fs=SR, output="sos")
    return signal.sosfilt(sos, x)


# --------------------------------------------------------------------------- enstrümanlar
def piano(f, dur, vel=0.7, rng=None):
    t = tvec(dur + 1.2)
    y = np.zeros_like(t)
    for k in range(1, 10):
        fk = f * k * np.sqrt(1 + 0.0004 * k * k)
        if fk > 9000:
            break
        tau = 3.2 / (1 + 0.85 * (k - 1)) * (260.0 / max(f, 80)) ** 0.25
        amp = (vel ** (0.6 + 0.12 * k)) / (k ** 1.12)
        y += amp * np.exp(-t / tau) * np.sin(2 * np.pi * fk * t + 0.3 * k)
        # hafif korus: ikinci tel
        y += 0.35 * amp * np.exp(-t / tau) * np.sin(2 * np.pi * fk * 1.0013 * t + 1.1 * k)
    y *= 1 - np.exp(-t / 0.004)
    if rng is not None:
        n = int(0.02 * SR)
        thump = lowpass(rng.standard_normal(n), 1800) * np.exp(-np.arange(n) / (0.004 * SR))
        y[:n] += 0.08 * vel * thump
    return release(y, t, dur, 0.18) * 0.55


def ep(f, dur, vel=0.7):
    """Rhodes benzeri FM elektrik piyano."""
    t = tvec(dur + 1.5)
    idx = (1.0 + 1.6 * vel) * np.exp(-t / 0.28) + 0.18
    y = np.sin(2 * np.pi * f * t + idx * np.sin(2 * np.pi * f * t))
    y += 0.22 * np.sin(2 * np.pi * 2 * f * t + 0.6 * idx * np.sin(2 * np.pi * 2 * f * t)) * np.exp(-t / 0.6)
    y += 0.12 * vel * np.sin(2 * np.pi * 14 * f * t) * np.exp(-t / 0.035)
    y *= np.exp(-t / (1.6 + 220.0 / max(f, 60))) * (1 - np.exp(-t / 0.003))
    return release(y, t, dur, 0.2) * 0.6


def musicbox(f, dur, vel=0.6):
    t = tvec(max(dur, 1.4) + 1.0)
    y = np.zeros_like(t)
    for ratio, amp, tau in ((1.0, 1.0, 1.7), (2.756, 0.30, 0.45), (5.404, 0.12, 0.2), (8.93, 0.05, 0.1)):
        fk = f * ratio
        if fk < 12000:
            y += amp * np.exp(-t / tau) * np.sin(2 * np.pi * fk * t)
    y *= 1 - np.exp(-t / 0.002)
    return y * 0.5 * vel


def pluck(f, dur, vel=0.6, rng=None):
    """Nylon tel / gitar benzeri sönümlü tını."""
    t = tvec(dur + 1.0)
    y = np.zeros_like(t)
    for k in range(1, 13):
        fk = f * k * (1 + 0.0002 * k * k)
        if fk > 8000:
            break
        y += (1.0 / k ** 1.1) * np.exp(-t / (1.3 / (0.7 + 0.5 * k))) * np.sin(2 * np.pi * fk * t + 0.5 * k)
    y *= 1 - np.exp(-t / 0.002)
    if rng is not None:
        n = int(0.012 * SR)
        y[:n] += 0.06 * vel * lowpass(rng.standard_normal(n), 3500) * np.exp(-np.arange(n) / (0.003 * SR))
    return release(y, t, dur, 0.1) * 0.5 * vel


def pad(freqs, dur, vel=0.5, attack=1.1, rel=1.4, rng=None, bright=1.0):
    t = tvec(dur + rel + 0.5)
    y = np.zeros_like(t)
    for f in freqs:
        for det in (-0.0032, 0.0, 0.0032):
            ph = rng.uniform(0, 2 * np.pi) if rng is not None else 0.0
            ff = f * (1 + det)
            wob = 0.0015 * np.sin(2 * np.pi * (0.23 + 0.1 * abs(det) * 100) * t + ph)
            for k in range(1, 7):
                amp = (1.0 / k ** 1.5) * (bright if k > 2 else 1.0)
                y += amp * np.sin(2 * np.pi * ff * k * t * (1 + wob) + ph * k)
    env = np.minimum(1.0, t / attack) ** 1.5
    y *= env
    y = release(y, t, dur, rel / 3)
    return y * vel * 0.045


def bass(f, dur, vel=0.7):
    t = tvec(dur + 0.4)
    y = np.sin(2 * np.pi * f * t) + 0.35 * np.sin(2 * np.pi * 2 * f * t) * np.exp(-t / 0.3)
    y *= (1 - np.exp(-t / 0.012)) * np.exp(-t / 1.1)
    return np.tanh(release(y, t, dur, 0.1) * 1.3) * 0.5 * vel


def kick(vel=0.8):
    t = tvec(0.45)
    fr = 42 + 100 * np.exp(-t / 0.028)
    ph = 2 * np.pi * np.cumsum(fr) / SR
    y = np.sin(ph) * np.exp(-t / 0.13) * (1 - np.exp(-t / 0.001))
    return y * vel * 0.9


def shaker(rng, vel=0.5):
    t = tvec(0.12)
    n = highpass(rng.standard_normal(len(t)), 5200)
    return n * np.exp(-t / 0.035) * (1 - np.exp(-t / 0.006)) * vel * 0.25


def clap(rng, vel=0.5):
    t = tvec(0.25)
    n = bandpass(rng.standard_normal(len(t)), 1100, 3200)
    env = np.exp(-t / 0.07)
    return n * env * vel * 0.22


def brush(rng, vel=0.5):
    t = tvec(0.2)
    n = bandpass(rng.standard_normal(len(t)), 2500, 9000)
    return n * np.exp(-t / 0.05) * (1 - np.exp(-t / 0.012)) * vel * 0.12


# --------------------------------------------------------------------------- yankı + mastering
def reverb_ir(rng, seconds=2.4, damp=5200):
    n = int(seconds * SR)
    t = np.arange(n) / SR
    out = []
    for _ in range(2):
        noise = rng.standard_normal(n)
        noise = lowpass(noise, damp)
        out.append(noise * np.exp(-t / (seconds / 5.5)))
    ir = np.stack(out)
    ir[:, : int(0.012 * SR)] *= np.linspace(0, 1, int(0.012 * SR))
    return ir / np.sqrt((ir ** 2).sum(axis=1, keepdims=True))


def master(mix, rng, wet=0.22, damp=5200, warm=0.0):
    L, R = mix.L, mix.R
    ir = reverb_ir(rng, damp=damp)
    wl = signal.fftconvolve(L, ir[0])[: len(L)]
    wr = signal.fftconvolve(R, ir[1])[: len(R)]
    L = L + wet * wl
    R = R + wet * wr
    out = np.stack([L, R])
    if warm > 0:
        out = np.stack([lowpass(c, 9000 - warm * 4000) for c in out])
    out = np.stack([highpass(c, 35) for c in out])
    # yumuşak sıkıştırma/doygunluk
    peak = np.max(np.abs(out)) + 1e-9
    out = np.tanh(out / peak * 1.05) / np.tanh(1.05)
    # başlangıç/bitiş
    n = out.shape[1]
    out[:, : int(0.3 * SR)] *= np.linspace(0, 1, int(0.3 * SR))
    out[:, -int(3.5 * SR):] *= np.linspace(1, 0, int(3.5 * SR))
    return out * 0.89


def write_wav(path, stereo):
    pcm = (np.clip(stereo.T, -1, 1) * 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def encode(wav, out):
    """İki geçişli, doğrusal ses seviyesi ayarı: dinamikleri ezmeden -15 LUFS."""
    import json
    probe = subprocess.run(
        ["ffmpeg", "-hide_banner", "-nostats", "-i", wav, "-af",
         "loudnorm=I=-15:TP=-1.5:LRA=11:print_format=json", "-f", "null", "-"],
        capture_output=True, text=True, check=True).stderr
    m = json.loads(probe[probe.rindex("{"):probe.rindex("}") + 1])
    flt = ("loudnorm=I=-15:TP=-1.5:LRA=11:linear=true:"
           f"measured_I={m['input_i']}:measured_TP={m['input_tp']}:"
           f"measured_LRA={m['input_lra']}:measured_thresh={m['input_thresh']}:"
           f"offset={m['target_offset']}")
    subprocess.run(
        ["ffmpeg", "-y", "-loglevel", "error", "-i", wav, "-af", flt,
         "-ar", "48000", "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", out],
        check=True,
    )


# --------------------------------------------------------------------------- beste
def melody_motif(rng, scale_notes, chord, lo, hi, patterns):
    """Bir ölçü için (vuruş, süre, nota) listesi; ilk/son nota akor sesi."""
    pat = patterns[rng.integers(len(patterns))]
    cands = [n for n in scale_notes if lo <= n <= hi]
    tones = [n for n in cands if (n % 12) in {c % 12 for c in chord}]
    notes = []
    cur = tones[rng.integers(len(tones))]
    for i, (b, d) in enumerate(pat):
        if i > 0:
            idx = cands.index(cur) + int(rng.choice([-2, -1, -1, 0, 1, 1, 2]))
            idx = max(0, min(len(cands) - 1, idx))
            cur = cands[idx]
        if i == len(pat) - 1:
            cur = min(tones, key=lambda n: abs(n - cur))
        notes.append((b, d, cur))
    return notes


def compose(cfg, seed):
    rng = np.random.default_rng(seed)
    bpm = cfg["bpm"]
    beat = 60.0 / bpm
    bar = 4 * beat
    prog = cfg["prog"]               # [{'pad': [...], 'bass': midi, 'arp': [...], 'tones': [...]}]
    per_cycle = len(prog)
    total_bars = int(np.ceil(TARGET_SECONDS / bar))
    mix = Mix(total_bars * bar + 4.0)
    scale = cfg["scale"]

    # Tema: bir ilerleme boyunca tekrar eden ana melodi (2 varyasyon)
    motifs = []
    for variant in range(2):
        motifs.append([melody_motif(rng, scale, c["tones"], cfg["mel_lo"], cfg["mel_hi"], cfg["rhythms"]) for c in prog])

    # Bölüm planı: her 'döngü' (ilerleme tekrarı) hangi katmanlarla çalınır
    layers_plan = cfg["layers"]       # döngü numarasına göre katman kümesi (listeler)
    for b in range(total_bars):
        cyc = b // per_cycle
        pos = b % per_cycle
        layers = layers_plan[min(cyc, len(layers_plan) - 1)] if cyc < len(layers_plan) else layers_plan[
            len(layers_plan) - 2 + (cyc % 2)]
        # son iki ölçü: sadeleşme
        if b >= total_bars - 2:
            layers = {"pad", "bell"} & set(layers) or {"pad"}
        t0 = b * bar
        ch = prog[pos]
        j = lambda: rng.normal(0, 0.006)  # insan hissi için zaman sapması
        v = lambda base: float(np.clip(base + rng.normal(0, 0.05), 0.2, 1.0))

        if "pad" in layers:
            mix.add(pad([hz(m) for m in ch["pad"][1:]], bar + 0.15, vel=cfg["pad_vel"], rng=rng, bright=cfg.get("bright", 1.0)), t0, 0, 1.0)
        if "bass" in layers:
            for bt, d in cfg["bass_pat"]:
                mix.add(bass(hz(ch["bass"]), d * beat * 0.95, v(0.7)), t0 + bt * beat + j(), 0, cfg["bass_gain"])
        if "arp" in layers:
            for k, (bt, d, idx) in enumerate(cfg["arp_pat"]):
                note = ch["arp"][idx % len(ch["arp"])]
                pan = -0.25 + 0.5 * ((k % 4) / 3.0)
                if cfg["arp_inst"] == "ep":
                    s = ep(hz(note), d * beat, v(0.62))
                elif cfg["arp_inst"] == "pluck":
                    s = pluck(hz(note), d * beat, v(0.7), rng)
                else:
                    s = piano(hz(note), d * beat, v(0.6), rng)
                mix.add(s, t0 + bt * beat + j(), pan, cfg["arp_gain"])
        if "melody" in layers:
            variant = 1 if (cyc // 2) % 2 else 0
            for bt, d, note in motifs[variant][pos]:
                if cfg["mel_inst"] == "piano":
                    s = piano(hz(note), d * beat, v(0.72), rng)
                elif cfg["mel_inst"] == "box":
                    s = musicbox(hz(note + 12), d * beat, v(0.7))
                else:
                    s = ep(hz(note), d * beat, v(0.7))
                mix.add(s, t0 + bt * beat + j(), 0.12, cfg["mel_gain"])
        if "bell" in layers:
            note = ch["tones"][0] + 24
            mix.add(musicbox(hz(note), 1.2, 0.5), t0 + 0.0, 0.3, 0.55)
            mix.add(musicbox(hz(ch["tones"][-1] + 24), 1.2, 0.45), t0 + 2 * beat, -0.3, 0.45)
        if "kick" in layers:
            for bt in cfg["kick_pat"]:
                mix.add(kick(0.75), t0 + bt * beat, 0, 0.75)
        if "shaker" in layers:
            for k in range(8):
                mix.add(shaker(rng, 0.7 if k % 2 == 0 else 0.45), t0 + k * 0.5 * beat + (0.012 if k % 2 else 0), 0.35, 0.8)
        if "clap" in layers:
            for bt in (1, 3):
                mix.add(clap(rng, 0.6), t0 + bt * beat, 0.1, 0.8)
        if "brush" in layers:
            for k in range(4):
                mix.add(brush(rng, 0.6), t0 + (k + 0.5) * beat, -0.3, 1.0)
    # Enerji eğrisi: az katmanlı bölümler daha sessiz, tam bölümler daha gür (yumuşak geçişli).
    per_bar = []
    for b in range(total_bars):
        cyc = b // per_cycle
        lay = layers_plan[min(cyc, len(layers_plan) - 1)] if cyc < len(layers_plan) else layers_plan[
            len(layers_plan) - 2 + (cyc % 2)]
        per_bar.append(0.42 + 0.58 * min(len(lay), 7) / 7.0)
    centers = (np.arange(total_bars) + 0.5) * bar
    env = np.interp(np.arange(mix.n) / SR, centers, per_bar)
    env = lowpass(env, 0.5, order=1)
    mix.L *= env
    mix.R *= env
    return master(mix, rng, wet=cfg.get("wet", 0.22), damp=cfg.get("damp", 5200), warm=cfg.get("warm", 0.0))


def major_scale(root, octaves=(2, 3, 4, 5, 6)):
    base = [0, 2, 4, 7, 9]  # majör pentatonik: gerilimsiz, "güzel" duyulur
    return sorted(root % 12 + 12 * o + s for o in octaves for s in base)


def minor_scale(root, octaves=(2, 3, 4, 5, 6)):
    base = [0, 3, 5, 7, 10]  # minör pentatonik
    return sorted(root % 12 + 12 * o + s for o in octaves for s in base)


R8 = [(0, 1.0), (1.0, 1.0), (2.0, 2.0)]
RHYTHMS = [
    [(0, 1.5), (1.5, 0.5), (2, 1), (3, 1)],
    [(0, 1), (1, 1), (2, 2)],
    [(0.5, 1), (1.5, 1), (2.5, 1.5)],
    [(0, 2), (2, 1), (3, 1)],
    [(0, 1), (1.5, 0.5), (2, 1), (3, 1)],
]
EIGHTHS = [(i * 0.5, 0.6, [0, 1, 2, 1, 0, 1, 2, 1][i]) for i in range(8)]
SLOW_ARP = [(0, 1.5, 0), (1.5, 1.5, 1), (3, 1.0, 2)]
ROLL_ARP = [(0, 1.0, 0), (0.5, 1.0, 1), (1.0, 1.0, 2), (1.5, 1.0, 3), (2.0, 1.0, 2), (2.5, 1.0, 1), (3.0, 1.0, 0), (3.5, 1.0, 1)]

# akor tanımları: pad=geniş dizilim, bass=kök, arp=arpej sesleri (alttan üste), tones=melodi için akor sesleri
C = dict(pad=[48, 55, 64, 67], bass=36, arp=[60, 64, 67, 72], tones=[60, 64, 67])
G = dict(pad=[43, 50, 62, 67], bass=31, arp=[59, 62, 67, 71], tones=[59, 62, 67])
Am = dict(pad=[45, 52, 64, 69], bass=33, arp=[57, 60, 64, 69], tones=[57, 60, 64])
F = dict(pad=[41, 48, 60, 65], bass=29, arp=[57, 60, 65, 69], tones=[57, 60, 65])
Em = dict(pad=[40, 47, 59, 67], bass=28, arp=[55, 59, 64, 67], tones=[55, 59, 64])
Dm = dict(pad=[38, 50, 57, 65], bass=26, arp=[57, 62, 65, 69], tones=[57, 62, 65])
D = dict(pad=[38, 50, 57, 66], bass=26, arp=[57, 62, 66, 69], tones=[57, 62, 66])
A = dict(pad=[45, 52, 61, 64], bass=33, arp=[57, 61, 64, 69], tones=[57, 61, 64])
Bm = dict(pad=[47, 54, 62, 66], bass=35, arp=[54, 59, 62, 66], tones=[54, 59, 62])
Gd = dict(pad=[43, 50, 59, 66], bass=31, arp=[55, 59, 62, 67], tones=[55, 59, 62])
Bb = dict(pad=[46, 53, 62, 65], bass=34, arp=[58, 62, 65, 70], tones=[58, 62, 65])
Fc = dict(pad=[41, 48, 57, 65], bass=29, arp=[57, 60, 65, 69], tones=[57, 60, 65])
Cf = dict(pad=[48, 55, 60, 64], bass=36, arp=[60, 64, 67, 72], tones=[60, 64, 67])
Gm = dict(pad=[43, 50, 58, 62], bass=31, arp=[58, 62, 65, 70], tones=[58, 62, 67])
Ebm = dict(pad=[39, 51, 58, 63], bass=27, arp=[55, 58, 63, 67], tones=[55, 58, 63])

FULL = {"pad", "bass", "arp", "melody", "kick", "shaker", "clap"}

MOODS = {
    # Neşeli: C majör, 108 bpm, I–V–vi–IV
    "neseli": dict(
        bpm=108, prog=[C, G, Am, F], scale=major_scale(0), rhythms=RHYTHMS, mel_lo=69, mel_hi=88,
        arp_inst="ep", arp_pat=EIGHTHS, arp_gain=0.55, mel_inst="piano", mel_gain=0.9,
        bass_pat=[(0, 1.4), (2, 1.4), (3.5, 0.5)], bass_gain=0.8, pad_vel=0.55, kick_pat=[0, 2.5], bright=1.0,
        layers=[{"pad", "arp"}, {"pad", "arp", "bass"}, {"pad", "arp", "bass", "shaker", "melody"},
                {"pad", "arp", "bass", "shaker", "melody", "kick"}, FULL, FULL,
                {"pad", "arp", "bass", "shaker", "melody", "kick"}, FULL,
                {"pad", "arp", "bass", "melody"}, FULL, FULL],
        wet=0.18,
    ),
    # Duygusal: La minör, 68 bpm, vi–IV–I–V
    "duygusal": dict(
        bpm=68, prog=[Am, F, C, G], scale=minor_scale(9), rhythms=RHYTHMS[1:4], mel_lo=64, mel_hi=84,
        arp_inst="piano", arp_pat=SLOW_ARP, arp_gain=0.8, mel_inst="piano", mel_gain=1.0,
        bass_pat=[(0, 3.8)], bass_gain=0.75, pad_vel=0.8, kick_pat=[], bright=0.6,
        layers=[{"pad", "arp"}, {"pad", "arp", "bass"}, {"pad", "arp", "bass", "melody"},
                {"pad", "arp", "bass", "melody", "bell"}, {"pad", "arp", "bass", "melody"},
                {"pad", "bell", "arp"}, {"pad", "arp", "bass", "melody"}],
        wet=0.30,
    ),
    # Huzurlu: Re majör, 84 bpm, I–V–vi–IV (gitar arpejleri)
    "huzurlu": dict(
        bpm=84, prog=[D, A, Bm, Gd], scale=major_scale(2), rhythms=RHYTHMS[:3], mel_lo=69, mel_hi=90,
        arp_inst="pluck", arp_pat=ROLL_ARP, arp_gain=0.8, mel_inst="box", mel_gain=0.9,
        bass_pat=[(0, 3.8)], bass_gain=0.6, pad_vel=0.65, kick_pat=[], bright=1.1,
        layers=[{"pad", "arp"}, {"pad", "arp", "bell"}, {"pad", "arp", "bass", "melody"},
                {"pad", "arp", "bass", "melody", "brush"}, {"pad", "arp", "bass", "melody", "brush", "bell"},
                {"pad", "arp", "bell"}, {"pad", "arp", "bass", "melody", "brush"}],
        wet=0.28,
    ),
    # Nostaljik: Fa majör, 76 bpm, müzik kutusu + sıcak pad + hafif "kaset" tonu
    "nostaljik": dict(
        bpm=76, prog=[F, Am, Bb, C], scale=major_scale(5), rhythms=RHYTHMS[2:5], mel_lo=72, mel_hi=91,
        arp_inst="ep", arp_pat=SLOW_ARP, arp_gain=0.6, mel_inst="box", mel_gain=1.0,
        bass_pat=[(0, 1.9), (2, 1.9)], bass_gain=0.65, pad_vel=0.85, kick_pat=[], bright=0.5,
        layers=[{"pad", "bell"}, {"pad", "bell", "arp"}, {"pad", "arp", "bass", "melody"},
                {"pad", "arp", "bass", "melody", "bell"}, {"pad", "arp", "bass", "melody", "brush"},
                {"pad", "bell", "arp"}, {"pad", "arp", "bass", "melody", "bell"}],
        wet=0.30, damp=3800, warm=1.0,
    ),
}


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(__file__), "..", "app", "src", "main", "assets", "music")
    os.makedirs(out_dir, exist_ok=True)
    only = set(sys.argv[2:])
    for i, (name, cfg) in enumerate(MOODS.items()):
        if only and name not in only:
            continue
        print("üretiliyor:", name, flush=True)
        audio = compose(cfg, seed=100 + i)
        with tempfile.TemporaryDirectory() as td:
            wav = os.path.join(td, name + ".wav")
            write_wav(wav, audio)
            encode(wav, os.path.join(out_dir, name + ".m4a"))
    print("tamam")


if __name__ == "__main__":
    main()
