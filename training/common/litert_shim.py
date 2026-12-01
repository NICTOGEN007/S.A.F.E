"""litert-torch nightly (0.11.0.dev) imports `tensorflow.lite.python.schema_py_generated` in layers/lora.py, but does not
depend on tensorflow. The same flatbuffer schema ships in `ai_edge_litert`, so we register it under the name litert-torch
asks for instead of installing the 500 MB tensorflow package. Call install() before importing litert_torch."""
import importlib
import sys
import types


def install() -> None:
    if "tensorflow.lite.python.schema_py_generated" in sys.modules:
        return
    try:
        import tensorflow  # noqa: F401  (a real TensorFlow is fine, nothing to do)
        return
    except ImportError:
        pass
    schema = importlib.import_module("ai_edge_litert.schema_py_generated")
    from importlib.machinery import ModuleSpec
    for name in ("tensorflow", "tensorflow.lite", "tensorflow.lite.python"):
        m = types.ModuleType(name)
        m.__spec__ = ModuleSpec(name, None, is_package=True)   # torch._dynamo calls find_spec() on every loaded module
        m.__path__ = []
        sys.modules.setdefault(name, m)
    sys.modules["tensorflow.lite.python.schema_py_generated"] = schema
    sys.modules["tensorflow.lite.python"].schema_py_generated = schema
