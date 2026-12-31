"""Regression checks for the shipped ELF and rejection of unsafe packaging.

Run: python scripts/test-android-native.py
This inspects binaries; it does not claim Android device execution.
"""
from pathlib import Path
import runpy
import struct
import unittest

API = runpy.run_path(str(Path(__file__).with_name("build-android-native.py")))


class AndroidNativeAuditTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = (API["DEST"] / "libmmd_engine.so").read_bytes()

    def test_shipped_library_has_complete_jni_and_only_android_system_dependencies(self):
        audit = API["audit_elf"](self.data)
        self.assertIn("libc.so", audit["needed"])
        self.assertNotIn("libc++_shared.so", audit["needed"])
        self.assertGreater(audit["native_func_exports"], 100)
        self.assertTrue(all(value >= 16384 for value in audit["load_segment_alignments"]))

    def test_wrong_cpu_is_rejected(self):
        data = bytearray(self.data)
        struct.pack_into("<H", data, 18, 62)  # x86_64, never valid for Quest
        with self.assertRaisesRegex(RuntimeError, "AArch64"):
            API["audit_elf"](bytes(data))

    def test_unexpected_runtime_library_is_rejected(self):
        self.assertIn(b"libdl.so\0", self.data)
        with self.assertRaisesRegex(RuntimeError, "runtime dependencies"):
            API["audit_elf"](self.data.replace(b"libdl.so\0", b"other.so\0", 1))

    def test_glibc_requirement_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "glibc"):
            API["audit_elf"](self.data + b"\0GLIBC_2.27\0")

    def test_missing_native_entrypoint_is_rejected(self):
        old = b"Java_com_shiroha_mmdskin_NativeFunc_GetVersion"
        self.assertIn(old, self.data)
        changed = self.data.replace(old, old.replace(b"GetVersion", b"BadVersion"), 1)
        with self.assertRaisesRegex(RuntimeError, "Missing Java JNI"):
            API["audit_elf"](changed)

    def test_exposed_cpp_abi_is_rejected(self):
        old = b"Java_com_shiroha_mmdskin_NativeFunc_GetVersion"
        changed = self.data.replace(old, b"_Z" + b"_" * (len(old) - 2), 1)
        with self.assertRaisesRegex(RuntimeError, r"C\+\+ ABI"):
            API["audit_elf"](changed)

    def test_accidentally_static_bionic_is_rejected(self):
        data = bytearray(self.data)
        header = struct.unpack_from("<16sHHIQQQIHHHHHH", data)
        sections = [struct.unpack_from("<IIQQQQIIQQ", data, header[6] + i * header[11])
                    for i in range(header[12])]
        removed = False
        for section in sections:
            if section[1] != 6:
                continue
            strings_section = sections[section[6]]
            strings = data[strings_section[4]:strings_section[4] + strings_section[5]]
            for offset in range(section[4], section[4] + section[5], 16):
                tag, value = struct.unpack_from("<qQ", data, offset)
                if tag == 1 and strings[value:strings.index(0, value)] == b"libc.so":
                    struct.pack_into("<qQ", data, offset, 21, 0)  # DT_DEBUG instead of DT_NEEDED
                    removed = True
        self.assertTrue(removed)
        with self.assertRaisesRegex(RuntimeError, "libc must remain dynamic"):
            API["audit_elf"](bytes(data))

    def test_four_kib_only_load_segments_are_rejected(self):
        data = bytearray(self.data)
        header = struct.unpack_from("<16sHHIQQQIHHHHHH", data)
        for i in range(header[10]):
            offset = header[5] + i * header[9]
            if struct.unpack_from("<I", data, offset)[0] == 1:
                struct.pack_into("<Q", data, offset + 48, 4096)
                break
        with self.assertRaisesRegex(RuntimeError, "16 KiB"):
            API["audit_elf"](bytes(data))


if __name__ == "__main__":
    unittest.main(verbosity=2)
