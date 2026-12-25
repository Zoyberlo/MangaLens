"""Makes the models for the phone's graphics chip out of the app's ONNX ones. See README.md."""

import argparse
import copy
import hashlib
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import flatbuffers
import numpy as np
import onnx
import onnxruntime
import onnxsim
from ai_edge_litert import schema_py_generated as tfl
from ai_edge_litert.interpreter import Interpreter, OpResolverType
from onnx import helper, numpy_helper

# What both readers answer with, in the order of LineScores.CLASSES; the blank comes before them.
# The apostrophe, quotation marks and dashes at the end are the typographic ones.
ALPHABET = Path(__file__).with_name("alphabet.txt").read_text(encoding="utf-8")

# Where the second reader has them among its 19,685 classes (OpenOcrReader.POSITIONS)
SECOND_READER_CLASSES = [0, *range(1, 95), 19684, 1560, 1561, 1556, 1557, 1553, 1552]

# How wide the first reader's lines are, and how many it takes at once. Of the longest, four at once take the chip
# as long as one after the other, and more memory
FIRST_SIZES = {192: 4, 320: 4, 640: 4, 1280: 1}
SECOND_WIDTHS = (64, 128, 256)
FINDER_SIZES = {"page": (1280, 896), "spread": (1280, 1792), "strip": (1280, 416)}


# The ONNX side: fixed sizes, no more classes than are asked for, nothing the chip can't do


def arrays_of(graph):
    return {each.name: numpy_helper.to_array(each) for each in graph.initializer}


def add_array(graph, array, name):
    graph.initializer.append(numpy_helper.from_array(array, name))
    return name


def simplified(model, shape=None):
    """[model] with the shape of its input given, and all that follows from it worked out."""
    shapes = {model.graph.input[0].name: shape} if shape else None
    model, is_equal = onnxsim.simplify(model, overwrite_input_shapes=shapes)
    if not is_equal:
        raise RuntimeError("the simplified model answers otherwise")
    return model


def first_reader(source, dictionary, lines, width):
    """
    paddle_rec_en.onnx for [lines] lines at a time, each [width] wide. Its attention is written with
    tensors of five dimensions, which LiteRT's OpenCL does not take: here in four, each of query, key and
    value on its own.
    """
    labels = [None, *(each if len(each) == 1 else None for each in dictionary), " "]
    kept = [0, *(labels.index(each) if each in labels else -1 for each in ALPHABET)]
    model = simplified(onnx.load(source), [lines, 3, 48, width])
    graph = model.graph
    arrays = arrays_of(graph)
    maker = {node.output[0]: node for node in graph.node}
    users = {}
    for node in graph.node:
        for name in node.input:
            users.setdefault(name, []).append(node)

    instead, dropped, count = {}, set(), 0
    for node in graph.node:
        if node.op_type != "Reshape" or len(arrays.get(node.input[1], ())) != 5:
            continue
        add = maker[node.input[0]]
        first = maker.get(add.input[0])
        product = first if first is not None and first.op_type == "MatMul" else maker[add.input[1]]
        bias = arrays[next(name for name in add.input if name in arrays)]
        weight = arrays[product.input[1]]
        heads, depth = arrays[node.input[1]][3:]
        turned = users[node.output[0]][0]
        assert turned.op_type == "Transpose"
        dropped |= {id(add), id(product), id(node), id(turned)}
        third = weight.shape[1] // 3
        made = []
        for part in users[turned.output[0]]:
            assert part.op_type == "Slice"
            at = int(arrays[part.input[1]][0])
            squeezed = users[part.output[0]][0]
            assert squeezed.op_type == "Squeeze"
            dropped |= {id(part), id(squeezed)}
            name = f"attention{count}_{at}"
            columns = slice(at * third, (at + 1) * third)
            weights = add_array(graph, weight[:, columns].copy(), f"{name}_w")
            biases = add_array(graph, bias[columns].copy(), f"{name}_b")
            shape = add_array(graph, np.array([lines, width // 8, heads, depth], np.int64), f"{name}_s")
            made += [
                helper.make_node("MatMul", [product.input[0], weights], [f"{name}_m"]),
                helper.make_node("Add", [f"{name}_m", biases], [f"{name}_a"]),
                helper.make_node("Reshape", [f"{name}_a", shape], [f"{name}_r"]),
                helper.make_node("Transpose", [f"{name}_r"], [squeezed.output[0]], perm=[0, 2, 1, 3]),
            ]
        instead[id(node)] = made
        count += 1
    nodes = []
    for node in graph.node:
        nodes += instead.get(id(node), [])
        if id(node) not in dropped:
            nodes.append(node)

    # A dimension added and taken away again
    for node in list(nodes):
        if node.op_type != "Unsqueeze":
            continue
        after = [each for each in nodes if node.output[0] in each.input]
        if len(after) == 1 and after[0].op_type == "Squeeze":
            for each in nodes:
                for index, name in enumerate(each.input):
                    if name == after[0].output[0]:
                        each.input[index] = node.input[0]
            nodes.remove(node)
            nodes.remove(after[0])

    # The last layer, only for what is asked for. A character the model does not know is never likely
    last = [node for node in nodes if node.op_type == "Softmax"][-1]
    add = next(node for node in nodes if last.input[0] in node.output)
    product = next(node for node in nodes if node.op_type == "MatMul" and node.output[0] in add.input)
    bias_name = next(name for name in add.input if name in arrays)
    columns = [max(each, 0) for each in kept]
    weight = arrays[product.input[1]][:, columns].copy()
    bias = arrays[bias_name][columns].copy()
    for index, each in enumerate(kept):
        if each < 0:
            weight[:, index] = 0
            bias[index] = -60
    product.input[1] = add_array(graph, weight, "last_w")
    add_array(graph, bias, "last_b")
    for index, name in enumerate(add.input):
        if name == bias_name:
            add.input[index] = "last_b"
    del graph.node[:]
    graph.node.extend(nodes)
    del graph.value_info[:]
    graph.output[0].type.tensor_type.shape.dim[2].dim_value = len(kept)
    known = [index for index, each in enumerate(kept) if each >= 0]
    return simplified(model), [kept[index] for index in known], known


def second_reader(source, width):
    """openocr_rec.onnx for a line [width] wide. Its int8 weights become plain numbers: the chip has none of the int8 steps."""
    model = simplified(onnx.load(source), [1, 3, 32, width])
    graph = model.graph
    arrays = arrays_of(graph)
    maker = {name: node for node in graph.node for name in node.output}
    renamed, dropped = {}, set()
    for node in graph.node:
        if node.op_type != "DequantizeLinear":
            continue
        name = node.input[0]
        if name in arrays:
            scale = arrays[node.input[1]]
            zero = arrays[node.input[2]] if len(node.input) > 2 and node.input[2] else np.zeros((), np.int32)
            axis = next((each.i for each in node.attribute if each.name == "axis"), 1)
            values = arrays[name].astype(np.int32)
            if np.ndim(scale) == 1 and scale.size > 1:
                shape = [1] * values.ndim
                shape[axis] = -1
                scale = scale.reshape(shape)
                zero = np.reshape(zero, shape) if np.size(zero) > 1 else zero
            plain = f"{node.output[0]}_plain"
            arrays[plain] = ((values - np.asarray(zero).astype(np.int32)) * scale).astype(np.float32)
            add_array(graph, arrays[plain], plain)
            renamed[node.output[0]] = plain
            dropped.add(id(node))
        elif name in maker and maker[name].op_type == "QuantizeLinear":
            renamed[node.output[0]] = maker[name].input[0]
            dropped |= {id(node), id(maker[name])}
    nodes = [node for node in graph.node if id(node) not in dropped]
    classes = 19685
    for node in nodes:
        for index, name in enumerate(node.input):
            while name in renamed:
                name = renamed[name]
            if name in arrays and classes in arrays[name].shape:
                axis = arrays[name].shape.index(classes)
                kept = np.take(arrays[name], SECOND_READER_CLASSES, axis).copy()
                name = add_array(graph, kept, f"last_{node.name}_{index}")
            node.input[index] = name
    del graph.node[:]
    graph.node.extend(nodes)
    del graph.value_info[:]
    graph.output[0].type.tensor_type.shape.dim[2].dim_value = len(SECOND_READER_CLASSES)
    return simplified(model), SECOND_READER_CLASSES, list(range(len(SECOND_READER_CLASSES)))


def off_by(source, model, classes, known, softmaxed):
    """How far [model] answers from [source] on noise, at the most."""
    shape = [each.dim_value for each in model.graph.input[0].type.tensor_type.shape.dim]
    noise = (np.random.RandomState(1).rand(*shape) * 2 - 1).astype(np.float32)

    def answer(of):
        session = onnxruntime.InferenceSession(of)
        return session.run(None, {session.get_inputs()[0].name: noise})[0]

    before = answer(str(source))[:, :, classes]
    if softmaxed:
        before = before / before.sum(-1, keepdims=True)
    return float(np.abs(before - answer(model.SerializeToString())[:, :, known]).max())


# From ONNX to LiteRT, and the file itself


def to_tflite(model, folder):
    """Through onnx2tf, which rewrites the file it is given: a copy in a folder of its own."""
    folder.mkdir(parents=True)
    onnx.save(model, folder / "model.onnx")
    tool = Path(sys.executable).with_name("onnx2tf")
    with open(folder / "log.txt", "w", encoding="utf-8") as log:
        subprocess.run([tool, "-i", "model.onnx", "-o", "out", "-n"], cwd=folder, stdout=log, stderr=log, check=True)
    return folder / "out" / "model_float32.tflite"


def loaded(path):
    return tfl.ModelT.InitFromObj(tfl.Model.GetRootAsModel(Path(path).read_bytes(), 0))


def saved(model, path):
    builder = flatbuffers.Builder(1024)
    builder.Finish(model.Pack(builder), b"TFL3")
    Path(path).write_bytes(builder.Output())
    return path


def with_known_sizes(path):
    """onnx2tf leaves some sizes of the second reader open, and OpenCL takes none of those: as they are in a run."""
    interpreter = Interpreter(
        str(path),
        experimental_op_resolver_type=OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES,
        experimental_preserve_all_tensors=True,
    )
    interpreter.allocate_tensors()
    given = interpreter.get_input_details()[0]
    interpreter.set_tensor(given["index"], np.zeros(given["shape"], np.float32))
    interpreter.invoke()
    sizes = {each["index"]: [int(size) for size in each["shape"]] for each in interpreter.get_tensor_details()}
    model = loaded(path)
    for index, tensor in enumerate(model.subgraphs[0].tensors):
        if index in sizes:
            tensor.shape = np.array(sizes[index], np.int32)
        tensor.shapeSignature = None
    return saved(model, path)


def reckoned_in_half(model):
    """The word for LiteRT that half precision will do."""
    buffer = tfl.BufferT()
    buffer.data = np.frombuffer(b"fp16accfp32", np.uint8)
    model.buffers.append(buffer)
    note = tfl.MetadataT()
    note.name = b"reduced_precision_support"
    note.buffer = len(model.buffers) - 1
    model.metadata = [*(model.metadata or []), note]


def halved(path):
    """Its weights in half precision: half the size, and what the chip reckons in anyway."""
    ops, types = tfl.BuiltinOperator, tfl.TensorType
    model = loaded(path)
    graph = model.subgraphs[0]
    code = tfl.OperatorCodeT()
    code.builtinCode = code.deprecatedBuiltinCode = ops.DEQUANTIZE
    code.version = 3
    model.operatorCodes.append(code)
    dequantize = len(model.operatorCodes) - 1
    heavy = {
        ops.CONV_2D, ops.DEPTHWISE_CONV_2D, ops.FULLY_CONNECTED, ops.TRANSPOSE_CONV, ops.ADD, ops.MUL, ops.SUB,
        ops.PRELU, ops.BATCH_MATMUL,
    }
    added, made = [], {}
    for operator in graph.operators:
        kind = model.operatorCodes[operator.opcodeIndex]
        operator.inputs = np.array(operator.inputs, np.int32)
        if max(kind.builtinCode, kind.deprecatedBuiltinCode) not in heavy:
            continue
        for index, number in enumerate(int(each) for each in operator.inputs):
            if number < 0:
                continue
            tensor = graph.tensors[number]
            data = model.buffers[tensor.buffer].data
            if tensor.type != types.FLOAT32 or data is None or len(data) == 0:
                continue
            if number not in made:
                half = copy.copy(tensor)
                half.name = (tensor.name if isinstance(tensor.name, bytes) else tensor.name.encode()) + b"_f16"
                half.type = types.FLOAT16
                buffer = tfl.BufferT()
                values = np.frombuffer(bytes(bytearray(data)), np.float32).astype(np.float16)
                buffer.data = np.frombuffer(values.tobytes(), np.uint8)
                model.buffers.append(buffer)
                half.buffer = len(model.buffers) - 1
                graph.tensors.append(half)
                step = tfl.OperatorT()
                step.opcodeIndex = dequantize
                step.inputs = np.array([len(graph.tensors) - 1], np.int32)
                whole = copy.copy(tensor)
                whole.buffer = 0
                graph.tensors.append(whole)
                made[number] = len(graph.tensors) - 1
                step.outputs = np.array([made[number]], np.int32)
                step.builtinOptionsType = 0
                added.append(step)
            operator.inputs[index] = made[number]
    used = {int(each) for operator in graph.operators for each in operator.inputs}
    for number in made:
        if number not in used:
            graph.tensors[number].buffer = 0
            graph.tensors[number].shape = np.array([1], np.int32)
            graph.tensors[number].shapeSignature = None
    graph.operators = [*added, *graph.operators]
    reckoned_in_half(model)
    live = {tensor.buffer for tensor in graph.tensors} | {note.buffer for note in model.metadata}
    for index, buffer in enumerate(model.buffers):
        if index not in live:
            buffer.data = None
    return saved(model, path)


def merged(paths, out):
    """One file with a signature for each of [paths], by its name, and every weight in it once."""
    whole = tfl.ModelT()
    whole.version = 3
    whole.description = b"MangaLens"
    whole.buffers = [tfl.BufferT()]
    whole.operatorCodes, whole.subgraphs, whole.signatureDefs, whole.metadata = [], [], [], []
    buffers, codes = {}, {}

    def buffer_of(model, index):
        data = model.buffers[index].data
        if data is None or len(data) == 0:
            return 0
        raw = bytes(bytearray(data))
        digest = hashlib.sha1(raw).digest()
        if digest not in buffers:
            buffer = tfl.BufferT()
            buffer.data = np.frombuffer(raw, np.uint8)
            whole.buffers.append(buffer)
            buffers[digest] = len(whole.buffers) - 1
        return buffers[digest]

    def named(name, tensor):
        entry = tfl.TensorMapT()
        entry.name = name
        entry.tensorIndex = int(tensor)
        return entry

    for name, path in paths.items():
        model = loaded(path)
        graph = model.subgraphs[0]
        for tensor in graph.tensors:
            tensor.buffer = buffer_of(model, tensor.buffer)
            tensor.shapeSignature = None
        for operator in graph.operators:
            code = model.operatorCodes[operator.opcodeIndex]
            key = (code.builtinCode, code.deprecatedBuiltinCode, code.version, code.customCode)
            if key not in codes:
                whole.operatorCodes.append(code)
                codes[key] = len(whole.operatorCodes) - 1
            operator.opcodeIndex = codes[key]
        graph.name = name.encode()
        whole.subgraphs.append(graph)
        signature = tfl.SignatureDefT()
        signature.signatureKey = name.encode()
        signature.subgraphIndex = len(whole.subgraphs) - 1
        signature.inputs = [named(b"in", graph.inputs[0])]
        signature.outputs = [named(b"out", graph.outputs[0])]
        whole.signatureDefs.append(signature)
    reckoned_in_half(whole)
    saved(whole, out)
    print(f"{out.name}: {', '.join(paths)}, {out.stat().st_size / 1e6:.1f} MB")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("assets", type=Path, help="the folder with the app's ONNX models; it is only read")
    parser.add_argument("out", type=Path, help="where the .tflite files go")
    options = parser.parse_args()
    options.out.mkdir(parents=True, exist_ok=True)
    dictionary = (options.assets / "paddle_rec_en_dict.txt").read_text(encoding="utf-8").splitlines()
    with tempfile.TemporaryDirectory(prefix="chip-models-") as folder:
        work = Path(folder)
        # onnx2tf has overwritten the models it was given before now
        for name in ("paddle_rec_en.onnx", "openocr_rec.onnx", "paddle_det.onnx"):
            shutil.copy(options.assets / name, work / name)

        parts = {}
        for width, lines in FIRST_SIZES.items():
            source = work / "paddle_rec_en.onnx"
            model, classes, known = first_reader(source, dictionary, lines, width)
            print(f"first reader, {width} wide: off by {off_by(source, model, classes, known, True):.1e}")
            parts[f"w{width}"] = halved(to_tflite(model, work / f"first{width}"))
        merged(parts, options.out / "lines.tflite")

        parts = {}
        for width in SECOND_WIDTHS:
            source = work / "openocr_rec.onnx"
            model, classes, known = second_reader(source, width)
            print(f"second reader, {width} wide: off by {off_by(source, model, classes, known, False):.1e}")
            parts[f"w{width}"] = halved(with_known_sizes(to_tflite(model, work / f"second{width}")))
        merged(parts, options.out / "second_lines.tflite")

        for name, (height, width) in FINDER_SIZES.items():
            model = simplified(onnx.load(work / "paddle_det.onnx"), [1, 3, height, width])
            path = halved(to_tflite(model, work / name))
            merged({name: path}, options.out / f"regions_{name}.tflite")


if __name__ == "__main__":
    main()
