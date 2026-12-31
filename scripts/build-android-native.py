"""Build and audit the self-contained Android ARM64 JNI engine (Python 3.10+).

Example: python scripts/build-android-native.py --ndk /path/to/android-ndk
Requires the Rust aarch64-linux-android target and an Android NDK r27+.
No Android device or launcher libraries are needed to build this engine.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / "rust_engine"
DEST = ROOT / "common/src/main/resources/natives/android-arm64"
TARGET = "aarch64-linux-android"


def source_digest() -> str:
    """Must match gradle/android-natives.gradle; excludes build outputs."""
    digest = hashlib.sha256()
    files = [p for p in ENGINE.rglob("*") if p.is_file()
             and not any(part in {"target", ".git", ".cargo"} for part in p.relative_to(ENGINE).parts)
             and p.suffix in {".rs", ".toml", ".lock", ".cpp", ".h", ".hpp", ".c"}]
    for path in sorted(files, key=lambda p: p.relative_to(ENGINE).as_posix()):
        digest.update(path.relative_to(ENGINE).as_posix().encode("utf-8"))
        digest.update(b"\0")
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def audit_elf(data: bytes) -> dict:
    if data[:6] != b"\x7fELF\x02\x01":
        raise RuntimeError("Expected a little-endian ELF64 shared object")
    header = struct.unpack_from("<16sHHIQQQIHHHHHH", data)
    if header[1] != 3 or header[2] != 183:
        raise RuntimeError("Expected ET_DYN / AArch64")
    sections = [struct.unpack_from("<IIQQQQIIQQ", data, header[6] + i * header[11])
                for i in range(header[12])]
    needed, exports = [], []
    for section in sections:
        if section[1] not in {6, 11}:
            continue
        string_section = sections[section[6]]
        strings = data[string_section[4]:string_section[4] + string_section[5]]
        def string(offset):
            return strings[offset:strings.index(b"\0", offset)].decode("utf-8")
        if section[1] == 6:
            for offset in range(section[4], section[4] + section[5], 16):
                tag, value = struct.unpack_from("<qQ", data, offset)
                if tag == 1:
                    needed.append(string(value))
        else:
            for offset in range(section[4], section[4] + section[5], section[9]):
                name, info, visibility, index, value, size = struct.unpack_from("<IBBHQQ", data, offset)
                if index != 0 and info >> 4 in {1, 2} and visibility & 3 == 0:
                    exports.append(string(name))
    allowed = {"libc.so", "libm.so", "libdl.so", "liblog.so"}
    if set(needed) - allowed:
        raise RuntimeError(f"Unexpected Android runtime dependencies: {needed}")
    if "libc.so" not in needed:
        raise RuntimeError("Android system libc must remain dynamic; never embed Bionic into a JNI library")
    if re.search(rb"GLIBC_[0-9]", data):
        raise RuntimeError("Desktop glibc dependency found in Android library")
    cpp_exports = [name for name in exports if name.startswith(("_Z", "__cxa_"))]
    if cpp_exports:
        raise RuntimeError(f"C++ ABI must remain private: {cpp_exports[:10]}")
    native_java = ROOT / "common/src/main/java/com/shiroha/mmdskin/NativeFunc.java"
    methods = re.findall(r"\bnative\s+\S+\s+(\w+)\s*\(", native_java.read_text(encoding="utf-8"))
    required = {"Java_com_shiroha_mmdskin_NativeFunc_" + name for name in methods}
    missing = required - set(exports)
    if missing:
        raise RuntimeError(f"Missing Java JNI entrypoints: {sorted(missing)}")
    alignments = []
    for i in range(header[10]):
        segment = struct.unpack_from("<IIQQQQQQ", data, header[5] + i * header[9])
        if segment[0] == 1:
            if segment[7] < 16384 or (segment[2] - segment[3]) % 16384:
                raise RuntimeError("LOAD segment is not compatible with 16 KiB Android pages")
            alignments.append(segment[7])
    return {"needed": sorted(needed), "native_func_exports": len(required),
            "jni_exports": len([name for name in exports if name.startswith("Java_")]),
            "load_segment_alignments": alignments}


def find_ndk(argument: str | None) -> Path:
    candidate = argument or os.environ.get("ANDROID_NDK_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    if candidate:
        ndk = Path(candidate).resolve()
    else:
        sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
        choices = list((Path(sdk) / "ndk").glob("*")) if sdk else []
        if not choices:
            raise RuntimeError("Pass --ndk or set ANDROID_NDK_HOME to an installed NDK r27+")
        ndk = max(choices, key=lambda p: tuple(int(x) for x in p.name.split(".") if x.isdigit()))
    revision = (ndk / "source.properties").read_text(encoding="utf-8")
    match = re.search(r"Pkg.Revision\s*=\s*(\d+)\.[^\r\n]+", revision)
    if not match or int(match.group(1)) < 27:
        raise RuntimeError("Android NDK r27+ is required for this 16 KiB-compatible build")
    return ndk


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk")
    parser.add_argument("--api", type=int, default=26)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    if args.verify_only:
        data = (DEST / "libmmd_engine.so").read_bytes()
        info = json.loads((DEST / "build-info.json").read_text(encoding="utf-8"))
        if hashlib.sha256(data).hexdigest() != info["library_sha256"] or source_digest() != info["source_sha256"]:
            raise RuntimeError("Android native or Rust sources changed; rebuild the Android engine")
        print(json.dumps(audit_elf(data), indent=2))
        return
    if args.api < 26:
        raise RuntimeError("Quest Android builds require Android API 26 or newer")
    ndk = find_ndk(args.ndk)
    host = {"Windows": "windows-x86_64", "Linux": "linux-x86_64", "Darwin": "darwin-x86_64"}[platform.system()]
    prebuilt = ndk / "toolchains/llvm/prebuilt" / host
    suffix = ".cmd" if platform.system() == "Windows" else ""
    exe = ".exe" if platform.system() == "Windows" else ""
    clang = prebuilt / "bin" / f"aarch64-linux-android{args.api}-clang{suffix}"
    clangxx = prebuilt / "bin" / f"aarch64-linux-android{args.api}-clang++{suffix}"
    if not clang.is_file() or not clangxx.is_file():
        raise RuntimeError(f"NDK compilers missing: {clang}")
    env = os.environ.copy()
    env["CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"] = str(clang)
    env["CC_aarch64_linux_android"] = str(clang)
    env["CXX_aarch64_linux_android"] = str(clangxx)
    env["AR_aarch64_linux_android"] = str(prebuilt / "bin" / ("llvm-ar" + exe))
    libdir = prebuilt / "sysroot/usr/lib/aarch64-linux-android"
    flags = env.get("CARGO_ENCODED_RUSTFLAGS", "")
    # API-specific system .so stubs must precede the root directory containing
    # libc++ archives AND static Bionic archives; otherwise -lc can embed libc.a.
    search = ["-Lnative=" + str(libdir / str(args.api)), "-Lnative=" + str(libdir)]
    env["CARGO_ENCODED_RUSTFLAGS"] = (flags + "\x1f" if flags else "") + "\x1f".join(search)
    cargo = shutil.which("cargo")
    if not cargo:
        raise RuntimeError("cargo is not on PATH; install Rust and rustup target add aarch64-linux-android")
    before = source_digest()
    # Pin the output location even when the caller has CARGO_TARGET_DIR or a
    # global Cargo build.target-dir configured; never package a stale local .so.
    command = [cargo, "build", "--release", "--lib", "--locked", "--target", TARGET,
               "--target-dir", str(ENGINE / "target")]
    if args.offline:
        command.append("--offline")
    subprocess.run(command, cwd=ENGINE, env=env, check=True)
    data = (ENGINE / "target" / TARGET / "release/libmmd_engine.so").read_bytes()
    audit = audit_elf(data)
    if source_digest() != before:
        raise RuntimeError("Rust sources changed during compilation; rebuild before packaging")
    revision = re.search(r"Pkg.Revision\s*=\s*([^\r\n]+)", (ndk / "source.properties").read_text()).group(1)
    info = {"target": TARGET, "android_api": args.api, "ndk_version": revision,
            "cxx_runtime": "private-static-libc++", "source_sha256": before,
            "library_sha256": hashlib.sha256(data).hexdigest(), **audit}
    DEST.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=DEST, prefix=".stage-") as temporary:
        staged = Path(temporary) / "libmmd_engine.so"
        staged.write_bytes(data)
        staged.replace(DEST / staged.name)
    (DEST / "build-info.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(info, indent=2))


if __name__ == "__main__":
    main()
