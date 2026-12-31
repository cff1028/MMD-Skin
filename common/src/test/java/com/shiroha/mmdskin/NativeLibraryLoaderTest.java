package com.shiroha.mmdskin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeLibraryLoaderTest {
    @Test void questLoadsOnlyItsEngineWithoutReplacingLauncherCppRuntime() {
        for (String architecture : new String[] {"aarch64", "arm64", "ARM64"}) {
            var libraries = NativeLibraryLoader.androidLibraries(architecture);
            assertEquals(1, libraries.size());
            assertEquals("/natives/android-arm64/libmmd_engine.so", libraries.getFirst().resourcePath());
            assertEquals("libmmd_engine.so", libraries.getFirst().fileName());
        }
    }

    @Test void androidX64DoesNotSelectDesktopLinuxOrAnArmLibrary() {
        assertEquals("/natives/android-amd64/libmmd_engine.so",
                NativeLibraryLoader.androidLibraries("x86_64").getFirst().resourcePath());
    }

    @Test void unsupportedAndroidAbiFailsBeforeLoadingWrongArchitecture() {
        assertThrows(UnsupportedOperationException.class, () -> NativeLibraryLoader.androidLibraries("armv7l"));
        assertThrows(UnsupportedOperationException.class, () -> NativeLibraryLoader.androidLibraries("riscv64"));
    }

    @Test void bundledQuestEngineIsElf64Aarch64() throws Exception {
        try (var input = NativeLibraryLoader.class.getResourceAsStream("/natives/android-arm64/libmmd_engine.so")) {
            assertNotNull(input, "Release resources must include the Quest engine");
            byte[] header = input.readNBytes(20);
            assertArrayEquals(new byte[] {0x7f, 'E', 'L', 'F', 2, 1}, java.util.Arrays.copyOf(header, 6));
            assertEquals(183, Byte.toUnsignedInt(header[18]) | Byte.toUnsignedInt(header[19]) << 8);
        }
    }
}
