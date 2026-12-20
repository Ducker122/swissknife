"""Reproducible conversion of the background-removal models to LiteRT (.tflite).

Models (both from https://github.com/xuebinqin/U-2-Net, code Apache-2.0):
  u2net   -> u2net_int8.tflite   default engine, int8 dynamic-range weights
  u2netp  -> u2netp_fp32.tflite  small fallback (used if u2net fails to load / OOM)

IS-Net is deliberately NOT here: its weights are trained on DIS5K, whose terms forbid
commercial use and redistribution. See CLAUDE.md before adding any model.

Each exported model:
  input  "input"  float32 [1, 320, 320, 3]  RGB scaled to 0..1 (normalisation is baked in)
  output          float32 [1, 320, 320, 1]  sigmoid saliency (fused d0 output), not min-max normalised

Usage (Python 3.12 venv with torch CPU, onnx, onnxsim, onnx2tf, tensorflow 2.19, ai_edge_litert, gdown, pillow):
  python tools/convert_model.py [--work tools/work] [--test-image path.jpg]
Outputs go to <work>/out together with SHA256SUMS and models.json.
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import shutil
import sys
import urllib.request
from pathlib import Path

import numpy as np

U2NET_COMMIT = "ac7e1c817ecab7c7dff5ce6b1abba61cd213ff29"
U2NET_CODE_URL = f"https://raw.githubusercontent.com/xuebinqin/U-2-Net/{U2NET_COMMIT}/model/u2net.py"
TEST_IMAGE_URL = f"https://raw.githubusercontent.com/xuebinqin/U-2-Net/{U2NET_COMMIT}/test_data/test_images/girl.png"
SIZE = 320
MEAN = (0.485, 0.456, 0.406)
STD = (0.229, 0.224, 0.225)

# Google Drive ids from the U-2-Net README (authors' official links).
# sha256 pins the exact weights the release was built from (None = print it, don't check).
MODELS = {
    "u2net": {"gdrive": "1ao1ovG1Qtx4b7EoskHXmi2E9rp5CHLcZ", "cls": "U2NET", "variants": ["int8"],
              "sha256": "10025a17f49cd3208afc342b589890e402ee63123d6f2d289a4a0903695cce58"},
    "u2netp": {"gdrive": "1rbSTGKAE-MTxBYHd-51l2hMOQPT_7EPy", "cls": "U2NETP", "variants": ["fp32"],
               "sha256": "e7567cde013fb64813973ce6e1ecc25a80c05c3ca7adbc5a54f3c3d90991b854"},
}

# The authors' .pth files use PyTorch's legacy (pre-1.6) pickle format, which torch.load can't
# open with weights_only=True. Instead of weights_only=False (arbitrary code execution), unpickle
# with an allow-list that only admits what a plain state_dict needs.
_ALLOWED_GLOBALS = {
    ("collections", "OrderedDict"),
    ("torch._utils", "_rebuild_tensor_v2"),
    ("torch._utils", "_rebuild_parameter"),
}


def _restricted_pickle_module():
    import pickle
    import types

    class Unpickler(pickle.Unpickler):
        def find_class(self, module, name):
            if (module, name) in _ALLOWED_GLOBALS or (module == "torch" and name.endswith("Storage")):
                return super().find_class(module, name)
            raise pickle.UnpicklingError(f"blocked global in weights file: {module}.{name}")

    mod = types.ModuleType("restricted_pickle")
    mod.Unpickler = Unpickler
    mod.load = lambda f, **kw: Unpickler(f, **kw).load()
    mod.__dict__.update({k: getattr(pickle, k) for k in ("UnpicklingError", "HIGHEST_PROTOCOL")})
    return mod


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch(url: str, dest: Path) -> Path:
    if not dest.exists():
        print(f"download {url}")
        dest.parent.mkdir(parents=True, exist_ok=True)
        urllib.request.urlretrieve(url, dest)
    return dest


def fetch_weights(name: str, gdrive_id: str, dest: Path, expected_sha: str | None) -> Path:
    if not dest.exists():
        import gdown

        dest.parent.mkdir(parents=True, exist_ok=True)
        gdown.download(id=gdrive_id, output=str(dest), quiet=False)
    digest = sha256(dest)
    print(f"{dest.name}: {dest.stat().st_size} bytes, sha256 {digest}")
    if expected_sha and digest != expected_sha:
        raise SystemExit(f"{dest.name} sha256 mismatch: expected {expected_sha}")
    return dest


def load_u2net_module(code: Path):
    spec = importlib.util.spec_from_file_location("u2net_arch", code)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def build_torch_model(mod, cls_name: str, weights: Path):
    import torch

    net = getattr(mod, cls_name)(3, 1)
    state = torch.load(weights, map_location="cpu", weights_only=False, pickle_module=_restricted_pickle_module())
    net.load_state_dict(state)
    net.eval()

    class Wrapped(torch.nn.Module):
        """Bakes ImageNet normalisation in and keeps only the fused output d0."""

        def __init__(self, inner):
            super().__init__()
            self.inner = inner
            self.register_buffer("mean", torch.tensor(MEAN).view(1, 3, 1, 1))
            self.register_buffer("std", torch.tensor(STD).view(1, 3, 1, 1))

        def forward(self, x):
            return self.inner((x - self.mean) / self.std)[0]

    return Wrapped(net).eval()


def export_onnx(model, path: Path) -> Path:
    import onnx
    import torch
    from onnxsim import simplify

    dummy = torch.rand(1, 3, SIZE, SIZE)
    torch.onnx.export(model, dummy, str(path), input_names=["input"], output_names=["mask"],
                      opset_version=17, dynamo=False)
    simplified, ok = simplify(onnx.load(str(path)))
    assert ok, "onnxsim check failed"
    onnx.save(simplified, str(path))
    return path


def onnx_to_saved_model(onnx_path: Path, out_dir: Path, sample_nhwc: np.ndarray) -> Path:
    import onnx2tf
    import onnx2tf.onnx2tf as o2t

    if out_dir.exists():
        shutil.rmtree(out_dir)
    # onnx2tf downloads a pickled sample-image .npy from its own repo for image-shaped inputs;
    # hand it our test image instead (no network, no pickle).
    o2t.download_test_image_data = lambda: sample_nhwc
    onnx2tf.convert(input_onnx_file_path=str(onnx_path), output_folder_path=str(out_dir),
                    output_signaturedefs=True, non_verbose=True)
    return out_dir


def to_tflite(saved_model: Path, variant: str, dest: Path) -> Path:
    if variant == "fp32":
        shutil.copy(next(saved_model.glob("*_float32.tflite")), dest)  # written by onnx2tf
        return dest
    import tensorflow as tf

    converter = tf.lite.TFLiteConverter.from_saved_model(str(saved_model))
    if variant == "int8":
        converter.optimizations = [tf.lite.Optimize.DEFAULT]  # dynamic-range: int8 weights, float activations
    elif variant == "fp16":
        converter.optimizations = [tf.lite.Optimize.DEFAULT]
        converter.target_spec.supported_types = [tf.float16]
    else:
        raise ValueError(variant)
    dest.write_bytes(converter.convert())
    return dest


def load_test_input(image: Path) -> np.ndarray:
    from PIL import Image

    im = Image.open(image).convert("RGB").resize((SIZE, SIZE), Image.BILINEAR)
    return (np.asarray(im, dtype=np.float32) / 255.0)[None]  # NHWC


def compare(torch_model, tflite_path: Path, x_nhwc: np.ndarray) -> dict:
    import torch
    from ai_edge_litert.interpreter import Interpreter

    with torch.no_grad():
        ref = torch_model(torch.from_numpy(x_nhwc.transpose(0, 3, 1, 2))).numpy()[0, 0]
    it = Interpreter(model_path=str(tflite_path))
    it.allocate_tensors()
    inp, out = it.get_input_details()[0], it.get_output_details()[0]
    assert list(inp["shape"]) == [1, SIZE, SIZE, 3], inp["shape"]
    it.set_tensor(inp["index"], x_nhwc)
    it.invoke()
    got = it.get_tensor(out["index"]).reshape(SIZE, SIZE)
    a, b = ref > 0.5, got > 0.5
    return {
        "mean_abs_diff": float(np.abs(ref - got).mean()),
        "iou_at_0.5": float((a & b).sum() / max((a | b).sum(), 1)),
        "input_shape": [int(v) for v in inp["shape"]],
        "output_shape": [int(v) for v in out["shape"]],
    }


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, default=Path(__file__).parent / "work")
    ap.add_argument("--test-image", type=Path)
    ap.add_argument("--only", choices=sorted(MODELS))
    args = ap.parse_args()
    work: Path = args.work.resolve()
    out = work / "out"
    out.mkdir(parents=True, exist_ok=True)

    code = fetch(U2NET_CODE_URL, work / "src" / f"u2net-{U2NET_COMMIT[:7]}.py")
    mod = load_u2net_module(code)
    test_image = args.test_image or fetch(TEST_IMAGE_URL, work / "src" / "girl.png")
    x = load_test_input(test_image)

    manifest = {}
    for name, spec in MODELS.items():
        if args.only and name != args.only:
            continue
        weights = fetch_weights(name, spec["gdrive"], work / "weights" / f"{name}.pth", spec["sha256"])
        model = build_torch_model(mod, spec["cls"], weights)
        onnx_path = export_onnx(model, work / f"{name}.onnx")
        saved = onnx_to_saved_model(onnx_path, work / f"{name}_tf", x)
        for variant in spec["variants"]:
            dest = out / f"{name}_{variant}.tflite"
            to_tflite(saved, variant, dest)
            check = compare(model, dest, x)
            manifest[dest.name] = {
                "model": name, "variant": variant, "bytes": dest.stat().st_size, "sha256": sha256(dest),
                "source_weights_sha256": sha256(weights), "source_commit": U2NET_COMMIT, **check,
            }
            print(json.dumps({dest.name: manifest[dest.name]}, indent=2))

    (out / "models.json").write_text(json.dumps(manifest, indent=2) + "\n")
    (out / "SHA256SUMS").write_text("".join(f"{v['sha256']}  {k}\n" for k, v in sorted(manifest.items())))
    print((out / "SHA256SUMS").read_text())


if __name__ == "__main__":
    main()
