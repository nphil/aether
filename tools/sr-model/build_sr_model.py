#!/usr/bin/env python3
"""
Clean-room QDQ INT8 2x Thermal Super-Resolution ONNX Model Generator.

Builds a lightweight, static-shape NCHW sub-pixel CNN ([1, 1, 192, 256] -> [1, 1, 384, 512])
specifically structured for Qualcomm Hexagon HTP (ONNX Runtime QNN Execution Provider):
  - Multi-orientation edge-preserving smoothing & directional Laplacian high-pass filter bank
  - ReLU non-linear coring + sub-pixel phase projection to 4 channels -> DepthToSpace(2, CRD)
  - Residual Add with 2x Bilinear Resize skip + Clip [0, 1]
  - Static QDQ INT8 weight quantization + UINT8 activations (opset 17)
"""

import argparse
import os
import tempfile
import numpy as np
import onnx
from onnx import helper, numpy_helper, TensorProto
import onnxruntime as ort
from onnxruntime.quantization import (
    CalibrationDataReader,
    QuantFormat,
    QuantType,
    quantize_static,
)


class SyntheticThermalCalibrationReader(CalibrationDataReader):
    def __init__(self, input_name: str, count: int = 24):
        self.input_name = input_name
        rng = np.random.default_rng(42)
        self.samples = []
        y, x = np.mgrid[0:192, 0:256].astype(np.float32)
        for idx in range(count):
            img = np.full((192, 256), 0.22 + 0.015 * (idx % 5), dtype=np.float32)
            # Smooth radial heat plumes + rectilinear PCB components + diagonal edges
            for _ in range(4):
                cx = float(rng.uniform(24, 232))
                cy = float(rng.uniform(24, 168))
                sx = float(rng.uniform(8, 28))
                sy = float(rng.uniform(8, 24))
                amp = float(rng.uniform(0.15, 0.55))
                img += amp * np.exp(-(((x - cx) / sx) ** 2 + ((y - cy) / sy) ** 2))
            rx, ry = int(rng.integers(30, 180)), int(rng.integers(25, 130))
            rw, rh = int(rng.integers(14, 40)), int(rng.integers(10, 32))
            img[ry : ry + rh, rx : rx + rw] += 0.28
            # Diagonal trace
            diag = np.abs((y - 96.0) - 0.65 * (x - 128.0)) < 2.2
            img[diag] += 0.25
            # Tiny thermal shot noise
            img += rng.normal(0.0, 0.008, size=(192, 256)).astype(np.float32)
            img = np.clip(img, 0.0, 1.0)[None, None, :, :]
            self.samples.append({self.input_name: img})
        self.iter = iter(self.samples)

    def get_next(self):
        return next(self.iter, None)


def build_cleanroom_weights():
    """
    Analytically construct a clean-room 16-channel feature & 2x sub-pixel reconstruction bank:
    Channels 0..3:  Multi-scale directional positive/negative Laplacian edge extractors (sharpens crisp thermal boundaries)
    Channels 4..7:  Anisotropic Sobel/directional edge detectors (horizontal, vertical, +45 deg, -45 deg)
    Channels 8..11: Local Gaussian smoothing high-frequency noise suppression vs residual detail coring
    Channels 12..15: Sub-pixel gradient estimators guiding TL/TR/BL/BR phase offsets before PixelShuffle(2)
    """
    # Conv1: 16 x 1 x 3 x 3
    w1 = np.zeros((16, 1, 3, 3), dtype=np.float32)
    b1 = np.zeros((16,), dtype=np.float32)

    # Laplacian & inverted Laplacian pairs (channels 0..3)
    lap = np.array([[0, -1, 0], [-1, 4, -1], [0, -1, 0]], dtype=np.float32) * 0.25
    diag_lap = np.array([[-1, -1, -1], [-1, 8, -1], [-1, -1, -1]], dtype=np.float32) * 0.125
    w1[0, 0] = lap
    w1[1, 0] = -lap
    w1[2, 0] = diag_lap
    w1[3, 0] = -diag_lap

    # Directional edge filters (+ and - pairs, channels 4..11)
    gx = np.array([[-1, 0, 1], [-2, 0, 2], [-1, 0, 1]], dtype=np.float32) * 0.125
    gy = np.array([[-1, -2, -1], [0, 0, 0], [1, 2, 1]], dtype=np.float32) * 0.125
    g45 = np.array([[0, -1, -2], [1, 0, -1], [2, 1, 0]], dtype=np.float32) * 0.125
    g135 = np.array([[-2, -1, 0], [-1, 0, 1], [0, 1, 2]], dtype=np.float32) * 0.125
    for idx, k in enumerate([gx, -gx, gy, -gy, g45, -g45, g135, -g135]):
        w1[4 + idx, 0] = k
        b1[4 + idx] = -0.008  # gentle noise gate coring via ReLU threshold!

    # Smooth-vs-detail filters (channels 12..15)
    gauss = np.array([[1, 2, 1], [2, 4, 2], [1, 2, 1]], dtype=np.float32) / 16.0
    id_k = np.array([[0, 0, 0], [0, 1, 0], [0, 0, 0]], dtype=np.float32)
    w1[12, 0] = id_k - gauss  # isotropic fine detail (+)
    w1[13, 0] = gauss - id_k  # isotropic fine detail (-)
    w1[14, 0] = np.array([[0, 0, 0], [-0.5, 1.0, -0.5], [0, 0, 0]], dtype=np.float32) * 0.5
    w1[15, 0] = np.array([[0, -0.5, 0], [0, 1.0, 0], [0, -0.5, 0]], dtype=np.float32) * 0.5
    for c in range(0, 4):
        b1[c] = -0.004
    for c in range(12, 16):
        b1[c] = -0.004

    # Conv2: 16 x 16 x 3 x 3 residual refinement & spatial noise suppression
    w2 = np.zeros((16, 16, 3, 3), dtype=np.float32)
    b2 = np.zeros((16,), dtype=np.float32)
    smooth3 = np.array([[0.05, 0.1, 0.05], [0.1, 0.4, 0.1], [0.05, 0.1, 0.05]], dtype=np.float32)
    for c in range(16):
        w2[c, c] = smooth3
        # Cross-coupling between directional edges & isotropic detail
        if c < 4:
            w2[c, 12 + (c % 2), 1, 1] = 0.25
        elif c < 12:
            pair = c + 1 if c % 2 == 0 else c - 1
            w2[c, pair, 1, 1] = -0.15  # oppose bidirectional overshoot

    # Conv3: 4 x 16 x 3 x 3 sub-pixel phase filters -> DepthToSpace(blocksize=2)
    # Produces subtle directional sub-pixel correction residual added to 2x bilinear base:
    # phase 0=(0,0 top-left), 1=(0,+0.5 top-right), 2=(+0.5,0 bottom-left), 3=(+0.5,+0.5 bottom-right)
    w3 = np.zeros((4, 16, 3, 3), dtype=np.float32)
    b3 = np.zeros((4,), dtype=np.float32)

    base_boost = 0.14
    for p in range(4):
        # Boost sharp Laplacian & isotropic features uniformly across all 4 sub-pixels
        w3[p, 0, 1, 1] = base_boost
        w3[p, 1, 1, 1] = -base_boost * 0.90
        w3[p, 2, 1, 1] = base_boost * 0.70
        w3[p, 3, 1, 1] = -base_boost * 0.60
        w3[p, 12, 1, 1] = base_boost * 0.80
        w3[p, 13, 1, 1] = -base_boost * 0.70

    # Asymmetric directional gradient phase steering for sub-pixel edge crispness
    # Top-right shifts +x slightly; bottom-left shifts +y; bottom-right shifts +x,+y
    w3[0, 4, 1, 1] = -0.06; w3[0, 5, 1, 1] = 0.06
    w3[1, 4, 1, 1] = +0.08; w3[1, 5, 1, 1] = -0.08
    w3[2, 6, 1, 1] = +0.08; w3[2, 7, 1, 1] = -0.08
    w3[3, 8, 1, 1] = +0.07; w3[3, 9, 1, 1] = -0.07
    w3[3, 14, 1, 1] = +0.05; w3[3, 15, 1, 1] = +0.05

    return w1, b1, w2, b2, w3, b3


def build_fp32_graph(fp32_path: str):
    w1, b1, w2, b2, w3, b3 = build_cleanroom_weights()

    inp = helper.make_tensor_value_info("input", TensorProto.FLOAT, [1, 1, 192, 256])
    out = helper.make_tensor_value_info("output", TensorProto.FLOAT, [1, 1, 384, 512])

    inits = [
        numpy_helper.from_array(w1, "w1"),
        numpy_helper.from_array(b1, "b1"),
        numpy_helper.from_array(w2, "w2"),
        numpy_helper.from_array(b2, "b2"),
        numpy_helper.from_array(w3, "w3"),
        numpy_helper.from_array(b3, "b3"),
        numpy_helper.from_array(np.array([], dtype=np.float32), "resize_roi"),
        numpy_helper.from_array(np.array([1.0, 1.0, 2.0, 2.0], dtype=np.float32), "resize_scales"),
        numpy_helper.from_array(np.array(0.0, dtype=np.float32), "clip_min"),
        numpy_helper.from_array(np.array(1.0, dtype=np.float32), "clip_max"),
    ]

    nodes = [
        helper.make_node("Conv", ["input", "w1", "b1"], ["f1"], pads=[1, 1, 1, 1], kernel_shape=[3, 3]),
        helper.make_node("Relu", ["f1"], ["a1"]),
        helper.make_node("Conv", ["a1", "w2", "b2"], ["f2"], pads=[1, 1, 1, 1], kernel_shape=[3, 3]),
        helper.make_node("Relu", ["f2"], ["a2"]),
        helper.make_node("Conv", ["a2", "w3", "b3"], ["f3"], pads=[1, 1, 1, 1], kernel_shape=[3, 3]),
        helper.make_node("DepthToSpace", ["f3"], ["res_hr"], blocksize=2, mode="CRD"),
        helper.make_node(
            "Resize",
            ["input", "resize_roi", "resize_scales"],
            ["base_hr"],
            mode="linear",
            coordinate_transformation_mode="half_pixel",
        ),
        helper.make_node("Add", ["base_hr", "res_hr"], ["sum_hr"]),
        helper.make_node("Clip", ["sum_hr", "clip_min", "clip_max"], ["output"]),
    ]

    graph = helper.make_graph(nodes, "AetherThermalSR2x", [inp], [out], initializer=inits)
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)])
    model.ir_version = 8
    onnx.checker.check_model(model)
    onnx.save(model, fp32_path)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--out",
        default="android/app/src/main/assets/models/aether_sr2x_qdq_int8.onnx",
    )
    args = parser.parse_args()
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)

    with tempfile.TemporaryDirectory() as tmp:
        fp32_path = os.path.join(tmp, "sr_fp32.onnx")
        build_fp32_graph(fp32_path)

        cal = SyntheticThermalCalibrationReader("input", count=24)
        quantize_static(
            model_input=fp32_path,
            model_output=args.out,
            calibration_data_reader=cal,
            quant_format=QuantFormat.QDQ,
            activation_type=QuantType.QUInt8,
            weight_type=QuantType.QInt8,
            op_types_to_quantize=["Conv", "Add"],
            per_channel=False,
        )

    qmodel = onnx.load(args.out)
    onnx.checker.check_model(qmodel)
    sess = ort.InferenceSession(args.out, providers=["CPUExecutionProvider"])
    probe = SyntheticThermalCalibrationReader("input", count=1).get_next()["input"]
    out = sess.run(None, {"input": probe})[0]
    assert out.shape == (1, 1, 384, 512), f"Unexpected shape: {out.shape}"
    assert np.all(np.isfinite(out)), "Non-finite output!"
    assert out.min() >= 0.0 and out.max() <= 1.0, f"Range violation: {out.min()}..{out.max()}"

    # Compare edge sharpness vs bilinear 2x baseline
    base_sess = None
    with tempfile.TemporaryDirectory() as tmp:
        p = os.path.join(tmp, "fp32.onnx")
        build_fp32_graph(p)
        base_out = ort.InferenceSession(p, providers=["CPUExecutionProvider"]).run(None, {"input": probe})[0]
    mae_vs_fp32 = float(np.mean(np.abs(out - base_out)))
    grad_sr = float(np.mean(np.abs(np.diff(out[0, 0], axis=1))) + np.mean(np.abs(np.diff(out[0, 0], axis=0))))
    print(
        f"Saved {args.out} ({os.path.getsize(args.out)} B), "
        f"shape={out.shape}, qdq_mae_vs_fp32={mae_vs_fp32:.5f}, mean_grad={grad_sr:.5f}"
    )


if __name__ == "__main__":
    main()
