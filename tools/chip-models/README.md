# The models for the phone's graphics chip

`convert.py` makes the five `.tflite` files among the app's assets out of the ONNX models beside them. Run it again when
one of those changes, or for another size.

```
python -m venv <a folder of its own>
<that>/python -m pip install onnx2tf==2.6.9 onnx==1.20.1 onnxsim==0.6.5 onnxruntime==1.26.0 ai-edge-litert==2.1.2 numpy==2.2.6 flatbuffers==25.12.19
<that>/python -X utf8 convert.py <repository>/app/src/main/assets <an empty folder>
```

Python 3.13 on Windows; about a minute and a quarter. onnx2tf overwrites the model it is given, so the script works on copies and
only reads the assets. **Never point onnx2tf at a file in the repository.**

What it does, in this order:

1. **Fixes the sizes** (onnxsim). OpenCL takes no open ones. A size is a signature of the file, `w192` or `page`.
2. **First reader:** writes the attention with four dimensions instead of five, each of query, key and value on its own, and leaves
   only our 101 characters and the blank in the last layer. The script prints how far its answers are from the original's on noise,
   made to add up to one again: under 1e-6.
3. **Second reader:** turns the int8 weights into plain numbers and drops the int8 steps between the layers, which the chip does
   not have; the same characters. It answers a little otherwise than the int8 model (the script prints by how much, on noise, in logits): that one
   rounds between its layers. On lines of text both read the same but for a few marks.
4. **onnx2tf**, ONNX to LiteRT with the channels last. The sizes it leaves open in the second reader are put in from a run.
5. **Halves the weights** and says in the file that half precision will do.
6. **Merges the sizes** into one file, every weight once.

The files come out the same each time but for names inside the two readers'. After a change bump `ChipModels.MODELS_VERSION`: the chip's
programs are kept under it.
