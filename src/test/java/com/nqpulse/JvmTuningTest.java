package com.nqpulse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmTuningTest {

    @Test
    void jarLaunchIsRelaunchedWithTheSameJarFlagsMarkerAndArguments() {
        List<String> cmd = JvmTuning.command("C:\\jdk\\bin\\java.exe", List.of("-Xmx2g"),
                "C:\\Users\\Vinoth M\\nqpulse.jar", "C:\\Users\\Vinoth M\\nqpulse.jar --mode=diff",
                new String[] {"--mode=diff"}, null);

        assertEquals(List.of("C:\\jdk\\bin\\java.exe", "-Xmx2g", "-XX:+UseCompactObjectHeaders",
                "-Dnqpulse.relaunched=true", "-jar", "C:\\Users\\Vinoth M\\nqpulse.jar", "--mode=diff"), cmd);
    }

    @Test
    void classPathLaunchIsRelaunchedWithTheMainClass() {
        List<String> cmd = JvmTuning.command("java", List.of("--enable-native-access=ALL-UNNAMED"),
                "target/classes;lib/a.jar", "com.nqpulse.NqPulseApplication --mode=live", new String[] {"--mode=live"}, null);

        assertEquals(List.of("java", "--enable-native-access=ALL-UNNAMED", "-XX:+UseCompactObjectHeaders",
                "-Dnqpulse.relaunched=true", "-cp", "target/classes;lib/a.jar", "com.nqpulse.NqPulseApplication",
                "--mode=live"), cmd);
    }

    @Test
    void aotCacheIsPassedWhenPresent() {
        List<String> cmd = JvmTuning.command("java", List.of(), "nqpulse.jar", "nqpulse.jar", new String[0],
                Path.of("D:/app/nqpulse.aot"));

        assertTrue(cmd.contains("-XX:AOTCache=" + Path.of("D:/app/nqpulse.aot")));
    }

    @Test
    void unrecognisableLaunchFormsAreNotRelaunched() {
        assertNull(JvmTuning.command(null, List.of(), "a.jar", "a.jar", new String[0], null));
        assertNull(JvmTuning.command("java", List.of(), "", "x", new String[0], null));
        assertNull(JvmTuning.command("java", List.of(), "a.jar", "", new String[0], null));
        assertNull(JvmTuning.command("java", List.of(), "other.jar", "a.jar --mode=live", new String[0], null));
    }

    @Test
    void callerSettingsOnTheFlagsAreRespected() {
        assertTrue(JvmTuning.userManaged(List.of("-Xmx1g", "-XX:-UseCompactObjectHeaders")));
        assertTrue(JvmTuning.userManaged(List.of("-XX:AOTCacheOutput=nqpulse.aot")));
        assertTrue(JvmTuning.userManaged(List.of("-XX:AOTCache=nqpulse.aot")));
        assertFalse(JvmTuning.userManaged(List.of("-Xmx1g", "--enable-native-access=ALL-UNNAMED")));
    }

    @Test
    void aotCacheIsLookedUpBesideTheJarOnly(@TempDir Path dir) throws IOException {
        Path jar = dir.resolve("nqpulse.jar");
        Files.writeString(jar, "");
        assertNull(JvmTuning.aotCacheNextTo(jar.toString()));
        Files.writeString(dir.resolve(JvmTuning.AOT_CACHE_FILE), "");
        assertEquals(dir.resolve(JvmTuning.AOT_CACHE_FILE).toAbsolutePath(), JvmTuning.aotCacheNextTo(jar.toString()));
        assertNull(JvmTuning.aotCacheNextTo("target/classes"));
        assertNull(JvmTuning.aotCacheNextTo(null));
    }
}
