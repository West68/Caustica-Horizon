"""Offline NVIDIA GPU dump decoding; requires the user-provided external Aftermath SDK DLL."""
import argparse
import ctypes as c
import json
from pathlib import Path
import struct
import zipfile

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("dump", type=Path)
p.add_argument("--dll", required=True, type=Path)
p.add_argument("--jar", required=True, type=Path)
p.add_argument("--debug-dir", type=Path)
p.add_argument("--output", required=True, type=Path)
a = p.parse_args()
API = 0x21B
sdk = c.WinDLL(str(a.dll.resolve()))

def function(name, args):
    f = getattr(sdk, "GFSDK_Aftermath_" + name)
    f.argtypes, f.restype = args, c.c_uint
    return f

def checked(result):
    if result != 1:
        raise RuntimeError(f"Aftermath result 0x{result:08x}")

class Spirv(c.Structure):
    _fields_ = [("data", c.c_void_p), ("size", c.c_uint)]

class Identifier(c.Structure):
    _fields_ = [("a", c.c_uint64), ("b", c.c_uint64)]

hash_shader = function("GetShaderHashSpirv", [c.c_uint, c.POINTER(Spirv), c.POINTER(c.c_uint64)])
shaders, names = {}, {}
with zipfile.ZipFile(a.jar) as jar:
    for name in jar.namelist():
        if not name.endswith(".spv"):
            continue
        data = jar.read(name)
        buf = c.create_string_buffer(data)
        code, key = Spirv(c.cast(buf, c.c_void_p), len(data)), c.c_uint64()
        checked(hash_shader(API, c.byref(code), c.byref(key)))
        shaders[key.value], names[key.value] = buf, name

get_id = function("GetShaderDebugInfoIdentifier", [c.c_uint, c.c_void_p, c.c_uint, c.POINTER(Identifier)])
debug = {}
if a.debug_dir:
    for file in a.debug_dir.glob("*.nvdbg"):
        data = file.read_bytes()
        buf, key = c.create_string_buffer(data), Identifier()
        checked(get_id(API, buf, len(data), c.byref(key)))
        debug[key.a, key.b] = buf

SET = c.WINFUNCTYPE(None, c.c_void_p, c.c_uint)
SHADER_CB = c.WINFUNCTYPE(None, c.POINTER(c.c_uint64), SET, c.c_void_p)
DEBUG_CB = c.WINFUNCTYPE(None, c.POINTER(Identifier), SET, c.c_void_p)
@SHADER_CB
def shader_lookup(key, set_data, user):
    buf = shaders.get(key[0])
    if buf is not None:
        set_data(buf, len(buf) - 1)
@DEBUG_CB
def debug_lookup(key, set_data, user):
    buf = debug.get((key[0].a, key[0].b))
    if buf is not None:
        set_data(buf, len(buf) - 1)

raw = a.dump.read_bytes()
# VK_EXT_device_fault prepends a versioned vendor header; native SDK callback dumps do not.
if len(raw) >= 56:
    size, version, vendor = struct.unpack_from("<III", raw)
    if version == 1 and vendor == 0x10DE:
        if not 56 <= size < len(raw):
            raise ValueError("invalid Vulkan vendor header length")
        raw = raw[size:]
data, decoder = c.create_string_buffer(raw), c.c_void_p()
create = function("GpuCrashDump_CreateDecoder", [c.c_uint, c.c_void_p, c.c_uint, c.POINTER(c.c_void_p)])
checked(create(API, data, len(raw), c.byref(decoder)))
try:
    generate = function("GpuCrashDump_GenerateJSON", [c.c_void_p, c.c_uint, c.c_uint, DEBUG_CB, SHADER_CB, c.c_void_p, c.c_void_p, c.POINTER(c.c_uint)])
    size = c.c_uint()
    checked(generate(decoder, 0x3FFF, 0, debug_lookup, shader_lookup, None, None, c.byref(size)))
    out = c.create_string_buffer(size.value)
    get = function("GpuCrashDump_GetJSON", [c.c_void_p, c.c_uint, c.c_void_p])
    checked(get(decoder, size.value, out))
    a.output.write_bytes(out.value)
    a.output.with_suffix(".shader-hashes.json").write_text(json.dumps(names, indent=2), encoding="utf-8")
    print(f"Decoded {len(raw)} bytes; {len(debug)} shader debug records; output: {a.output}")
finally:
    checked(function("GpuCrashDump_DestroyDecoder", [c.c_void_p])(decoder))
