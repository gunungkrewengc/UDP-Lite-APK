import os
import re
import sys

def parse_jni_type(sig, idx):
    arr_dim = 0
    while idx < len(sig) and sig[idx] == '[':
        arr_dim += 1
        idx += 1
    c = sig[idx]
    prim = {
        'V': 'void',
        'Z': 'boolean',
        'B': 'byte',
        'C': 'char',
        'S': 'short',
        'I': 'int',
        'J': 'long',
        'F': 'float',
        'D': 'double',
    }
    if c in prim:
        base = prim[c]
        idx += 1
    elif c == 'L':
        end = sig.index(';', idx)
        cls = sig[idx + 1:end].replace('/', '.')
        if cls.startswith('java.lang.'):
            cls = cls[len('java.lang.'):]
        base = cls
        idx = end + 1
    else:
        raise ValueError(f"Unsupported JNI type at {idx} in {sig}")
    return base + ('[]' * arr_dim), idx

def parse_jni_sig(sig):
    assert sig.startswith('('), f"Invalid JNI sig: {sig}"
    idx = 1
    params = []
    while sig[idx] != ')':
        t, idx = parse_jni_type(sig, idx)
        params.append(t)
    ret, idx = parse_jni_type(sig, idx + 1)
    return params, ret

def patch_and_sync(sockstun_dir, out_java_path):
    jni_files = []
    for root, _, files in os.walk(sockstun_dir):
        for fn in files:
            if fn == 'hev-jni.c':
                jni_files.append(os.path.join(root, fn))
    if not jni_files:
        raise RuntimeError("hev-jni.c tidak ditemukan di /tmp/sockstun")

    jni_path = jni_files[0]
    with open(jni_path, 'r', encoding='utf-8') as f:
        src = f.read()

    patched, count = re.subn(
        r'(\(\s*\*\s*env\s*\)\s*->\s*FindClass\s*\(\s*env\s*,).*?(\)\s*;)',
        r'\1 "hev/sockstun/TProxyService"\2',
        src,
        flags=re.S,
    )
    if count == 0:
        patched, count = re.subn(
            r'(env\s*->\s*FindClass\s*\().*?(\)\s*;)',
            r'\1"hev/sockstun/TProxyService"\2',
            src,
            flags=re.S,
        )
    if count == 0:
        raise RuntimeError("Tidak menemukan FindClass di hev-jni.c!")

    with open(jni_path, 'w', encoding='utf-8') as f:
        f.write(patched)

    methods = re.findall(r'\{\s*"([^"]+)"\s*,\s*"(\([^)]*\)[A-Za-z0-9_/;[\]]+)"\s*,', patched)
    print("Detected JNINativeMethod entries:", methods)
    if not methods:
        raise RuntimeError("Tidak ada JNINativeMethod di hev-jni.c!")

    decls = []
    start_call = None
    stop_call = None
    stats_call = None

    for name, sig in methods:
        params, ret = parse_jni_sig(sig)
        param_str = ", ".join(f"{t} a{i}" for i, t in enumerate(params))
        decls.append(f"    public static native {ret} {name}({param_str});")
        if name == "TProxyStartService":
            if params == ["String", "int"]:
                start_call = "TProxyStartService(configPath, fd);"
            elif params == ["byte[]", "int"]:
                start_call = "TProxyStartService(configYaml.getBytes(java.nio.charset.StandardCharsets.UTF_8), fd);"
        elif name == "TProxyStopService" and params == []:
            stop_call = "TProxyStopService();"
        elif name == "TProxyGetStats" and params == [] and ret == "long[]":
            stats_call = "return TProxyGetStats();"

    if not start_call:
        raise RuntimeError(f"Tidak menemukan TProxyStartService yang didukung di {methods}")
    if not stop_call:
        stop_call = "// no-op"
    if not stats_call:
        stats_call = "return new long[]{0L, 0L, 0L, 0L};"

    java_code = (
        "package hev.sockstun;\n\n"
        "public class TProxyService {\n"
        "    private static volatile boolean loaded = false;\n"
        "    private static volatile String loadError = null;\n\n"
        "    public static synchronized boolean ensureLoaded() {\n"
        "        if (loaded) return true;\n"
        "        try {\n"
        "            System.loadLibrary(\"hev-socks5-tunnel\");\n"
        "            loaded = true;\n"
        "            loadError = null;\n"
        "            return true;\n"
        "        } catch (Throwable t) {\n"
        "            loadError = t.getClass().getSimpleName() + \": \" + t.getMessage();\n"
        "            return false;\n"
        "        }\n"
        "    }\n\n"
        "    public static String getLoadError() {\n"
        "        return loadError;\n"
        "    }\n\n"
        "    public static void startSafe(String configPath, String configYaml, int fd) {\n"
        "        if (!ensureLoaded()) {\n"
        "            throw new IllegalStateException(\"Gagal memuat libhev-socks5-tunnel.so -> \" + loadError);\n"
        "        }\n"
        f"        {start_call}\n"
        "    }\n\n"
        "    public static void stopSafe() {\n"
        "        if (!loaded) return;\n"
        f"        {stop_call}\n"
        "    }\n\n"
        "    public static long[] getStatsSafe() {\n"
        "        if (!loaded) return new long[]{0L, 0L, 0L, 0L};\n"
        f"        {stats_call}\n"
        "    }\n\n"
        + "\n".join(decls)
        + "\n}\n"
    )

    os.makedirs(os.path.dirname(out_java_path), exist_ok=True)
    with open(out_java_path, 'w', encoding='utf-8') as f:
        f.write(java_code)

if __name__ == '__main__':
    patch_and_sync(sys.argv[1], sys.argv[2])
