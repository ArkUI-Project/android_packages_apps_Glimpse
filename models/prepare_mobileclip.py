#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The ArkUI Project
# SPDX-License-Identifier: Apache-2.0

"""Prepare the MobileCLIP S0 encoder graphs for the ONNX Runtime CPU provider."""

import argparse
from pathlib import Path

import numpy as np
import onnx
from onnx import numpy_helper


def convert(source: Path, destination: Path) -> None:
    model = onnx.load(source)
    graph = model.graph
    initializers = {tensor.name: tensor for tensor in graph.initializer}
    shifted = {}

    def unsigned(name: str) -> str:
        if name not in shifted:
            values = numpy_helper.to_array(initializers[name])
            if values.dtype != np.int8:
                raise ValueError(f"Expected signed INT8 in {name}")
            # Both terms shift together, so the integer convolution uses identical values.
            converted = (values.astype(np.int16) + 128).astype(np.uint8)
            renamed = f"{name}_arkui_uint8"
            graph.initializer.append(numpy_helper.from_array(converted, renamed))
            shifted[name] = renamed
        return shifted[name]

    for node in graph.node:
        if node.op_type != "ConvInteger":
            continue
        if len(node.input) != 4 or node.input[1] not in initializers or node.input[3] not in initializers:
            raise ValueError(f"Expected static weight and weight zero point in {node.name}")
        if initializers[node.input[1]].data_type != onnx.TensorProto.INT8:
            continue
        node.input[1] = unsigned(node.input[1])
        node.input[3] = unsigned(node.input[3])

    if not shifted:
        raise ValueError("No signed ConvInteger weights found. Check the source model revision.")
    used = {name for node in graph.node for name in node.input}
    for tensor in list(graph.initializer):
        if tensor.name in shifted and tensor.name not in used:
            graph.initializer.remove(tensor)
    metadata = model.metadata_props.add()
    metadata.key = "ArkUI model derivation"
    metadata.value = "MobileCLIP S0 Research Model. ConvInteger weights and zero points shifted to UINT8."
    onnx.checker.check_model(model)
    with destination.open("xb") as stream:
        stream.write(model.SerializeToString())


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    options = parser.parse_args()
    convert(options.source, options.destination)


if __name__ == "__main__":
    main()
