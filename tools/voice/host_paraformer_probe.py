#!/usr/bin/env python3
"""Host probe for the built-in Paraformer voice model (v1.0.45, track A).

Runs the same model + tokens + wav the app ships, through
``sherpa-onnx==2.0.1`` (the same version as the AAR), with a config that
mirrors the app's (see ParaformerVoiceEngine.create: feat 16 kHz / 80 dim,
num_threads 2, modeling_unit "cjkchar", decoding_method "greedy_search").

This tests the MODEL, not the app's JNI wiring: a green run here means the
model itself can produce text; the emulator connected test (track B) is
what tests the real JNI path. Do not quote a green host probe as "fixed
on the phone".

Usage:
    python3 tools/voice/host_paraformer_probe.py \
        --model build/paraformer-model/model.int8.onnx \
        --tokens build/paraformer-model/tokens.txt \
        --wav build/paraformer-model/test_wavs/0.wav \
        [--wav build/paraformer-model/test_wavs/1.wav ...]

Exit 0 when every wav decodes to >= 10 non-blank characters; exit 1
otherwise. The official expected text (sherpa docs) is printed for a
human to compare against, never hard-asserted: cross-ORT builds may
differ by one character (the docs themselves show "楼缸" vs "楼高"
between the small and large int8 models).
"""

import argparse
import sys
import time
import wave

# Official expected output (sherpa-onnx docs for this model, int8), for
# human comparison only — never an exact-match assertion.
EXPECTED = {
    "0.wav": "对我做了介绍啊那么我想说的是呢大家如果对我的研究感兴趣呢",
    "1.wav": "重点呢想谈三个问题首先呢就是这一轮全球金融动荡的表现",
}


def read_wav(path):
    """Read a 16 kHz mono 16-bit wav into a float list (-1..1)."""
    with wave.open(path, "rb") as w:
        n_channels = w.getnchannels()
        sample_width = w.getsampwidth()
        sample_rate = w.getframerate()
        n_frames = w.getnframes()
        raw = w.readframes(n_frames)
    if sample_width != 2:
        raise SystemExit(f"{path}: expected 16-bit wav, got {sample_width * 8}-bit")
    if n_channels != 1:
        raise SystemExit(f"{path}: expected mono wav, got {n_channels} channels")
    if sample_rate != 16000:
        raise SystemExit(f"{path}: expected 16 kHz wav, got {sample_rate} Hz")
    import struct

    shorts = struct.unpack(f"<{len(raw) // 2}h", raw)
    samples = [s / 32768.0 for s in shorts]
    return samples, sample_rate, n_frames


def ort_version():
    """Best-effort: the ORT version bundled inside the sherpa-onnx wheel."""
    try:
        import onnxruntime

        return onnxruntime.__version__
    except Exception:
        pass
    try:
        import sherpa_onnx
        import subprocess

        # The wheel vendors libonnxruntime.so; its filename carries no
        # version, so fall back to strings on the bundled .so.
        import glob
        import os

        base = os.path.dirname(sherpa_onnx.__file__)
        for so in glob.glob(os.path.join(base, "**", "libonnxruntime*.so*"), recursive=True):
            out = subprocess.run(
                ["strings", so], capture_output=True, text=True, timeout=60
            ).stdout
            for line in out.splitlines():
                if line.startswith("1.") and len(line) < 12 and line.count(".") == 2:
                    return f"{line} (from bundled {os.path.basename(so)})"
    except Exception:
        pass
    return "unknown"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True, help="model.int8.onnx")
    parser.add_argument("--tokens", required=True, help="tokens.txt")
    parser.add_argument("--wav", required=True, action="append", help="wav to decode")
    args = parser.parse_args()

    import sherpa_onnx

    print(f"VOICE145 host sherpa-onnx={getattr(sherpa_onnx, '__version__', '2.0.1')} ort={ort_version()}")

    t0 = time.monotonic()
    # NOTE: the 2.0.1 Python from_paraformer() takes no modeling_unit
    # argument — the C++ default is "cjkchar", the same value the app
    # sets explicitly, so the config still mirrors the app.
    recognizer = sherpa_onnx.OfflineRecognizer.from_paraformer(
        paraformer=args.model,
        tokens=args.tokens,
        num_threads=2,
        sample_rate=16000,
        feature_dim=80,
        decoding_method="greedy_search",
    )
    create_ms = int((time.monotonic() - t0) * 1000)
    print(f"VOICE145 host engine-create {create_ms}ms last=engine-create")

    ok = True
    for wav_path in args.wav:
        samples, sample_rate, n_frames = read_wav(wav_path)
        duration_s = n_frames / sample_rate
        print(f"VOICE145 host wav={wav_path} samples={n_frames} duration={duration_s:.3f}s")
        t0 = time.monotonic()
        stream = recognizer.create_stream()
        # 2.0.1 Python API: accept_waveform(sample_rate, waveform),
        # decode_stream(stream), result via stream.result.text.
        stream.accept_waveform(sample_rate, samples)
        recognizer.decode_stream(stream)
        text = stream.result.text.strip()
        decode_ms = int((time.monotonic() - t0) * 1000)
        print(f"VOICE145 host decode {decode_ms}ms text={text!r} last=decode")
        name = wav_path.rsplit("/", 1)[-1]
        if name in EXPECTED:
            print(f"VOICE145 host expected[{name}]={EXPECTED[name]!r} (human reference only)")
        if len(text) < 10:
            print(f"VOICE145 host FAIL {wav_path}: decoded text too short ({len(text)} chars)")
            ok = False
        else:
            print(f"VOICE145 host PASS {wav_path}: {len(text)} chars")
    print(f"VOICE145 host engine-create {create_ms}ms last={'done' if ok else 'failed-at=decode'}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
