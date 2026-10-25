package com.nqpulse;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;

import com.sun.management.HotSpotDiagnosticMXBean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applies the JVM flags nqPulse wants from inside Java, so {@code java -jar nqpulse.jar} needs no launcher
 * arguments or environment variables. A HotSpot flag cannot be switched on in a running VM and the jar
 * manifest cannot carry {@code -XX} options, so the one Java-side mechanism is a <b>self-relaunch</b>:
 * {@code main} checks whether the flags are already in effect and, if not, starts a second JVM — the same
 * executable, the same VM arguments, the same jar or class path, the same program arguments — with the flags
 * added and a marker property set, inherits its stdio, waits for it and exits with its code. The relaunched
 * child sees the marker and runs the application normally. Cost: one extra JVM start (a few hundred ms) and a
 * parked parent process for the life of the app.
 *
 * <p><b>Flags applied.</b> {@code -XX:+UseCompactObjectHeaders} (JEP 519, a product flag since Java 25):
 * every object header shrinks from 12 to 8 bytes, which matters for the millions of small {@code Bar},
 * {@code Tick} and {@code CandleUpdate} objects a backtest allocates. And, when a file named
 * {@value #AOT_CACHE_FILE} sits next to the jar, {@code -XX:AOTCache=} that file (JEP 514/515 ahead-of-time
 * class loading + method profiles) for faster start-up of the analysis modes; the cache is produced by a
 * one-off training run, see {@code CLAUDE.md}.
 *
 * <p><b>When it stays out of the way.</b> No relaunch when the marker property is set (we are the child),
 * when the VM is not HotSpot, when the caller already decided about these flags on the command line
 * ({@code UseCompactObjectHeaders} or {@code AOTCache} present in the VM arguments — e.g. a training run),
 * or when the flags are already on (a JDK whose default enables them). Tests never go through {@code main},
 * so they are unaffected.
 */
public final class JvmTuning {

    private static final Logger log = LoggerFactory.getLogger(JvmTuning.class);

    static final String RELAUNCHED_PROPERTY = "nqpulse.relaunched";
    static final String AOT_CACHE_FILE = "nqpulse.aot";
    static final List<String> FLAGS = List.of("-XX:+UseCompactObjectHeaders");
    private static final long CHILD_SHUTDOWN_WAIT_SECONDS = 25;

    private JvmTuning() {
    }

    /**
     * Runs the application in a tuned child JVM if this one lacks the flags; returns the child's exit code,
     * which the caller should exit with. Empty means "run the application in this JVM" — either the flags are
     * already in effect (or deliberately set by the caller), or the relaunch could not be attempted.
     */
    public static OptionalInt relaunch(String[] args) {
        List<String> vmArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
        if (Boolean.getBoolean(RELAUNCHED_PROPERTY)) {
            log.info("Tuned JVM (pid {}): UseCompactObjectHeaders={}", ProcessHandle.current().pid(), compactHeadersEnabled());
            return OptionalInt.empty();
        }
        if (userManaged(vmArgs) || compactHeadersEnabled()) {
            return OptionalInt.empty();
        }
        String classPath = System.getProperty("java.class.path");
        List<String> command = command(javaExecutable(), vmArgs, classPath,
                System.getProperty("sun.java.command"), args, aotCacheNextTo(classPath));
        if (command == null) {
            return OptionalInt.empty();
        }
        try {
            log.info("Relaunching with {} (pid {} waits for the tuned JVM)", FLAGS, ProcessHandle.current().pid());
            Process child = new ProcessBuilder(command).inheritIO().start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> stopChild(child), "nqpulse-child-stop"));
            return OptionalInt.of(child.waitFor());
        } catch (Exception e) {
            log.warn("Relaunch failed ({}); continuing in this JVM without {}", e.toString(), FLAGS);
            return OptionalInt.empty();
        }
    }

    /**
     * The child's command line: the java executable, the inherited VM arguments, the tuning flags, the AOT
     * cache (if any), the marker property, then the same launch form as the parent — {@code -jar <jar>} when
     * the class path IS the launched jar ({@code sun.java.command} starts with it), else
     * {@code -cp <classPath> <mainClass>} — followed by the program arguments. Null when the launch form
     * cannot be recognised. Pure, for testing.
     */
    static List<String> command(String java, List<String> vmArgs, String classPath, String sunJavaCommand,
                                String[] args, Path aotCache) {
        if (java == null || classPath == null || classPath.isBlank() || sunJavaCommand == null || sunJavaCommand.isBlank()) {
            return null;
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(java);
        cmd.addAll(vmArgs);
        cmd.addAll(FLAGS);
        if (aotCache != null) {
            cmd.add("-XX:AOTCache=" + aotCache);
        }
        cmd.add("-D" + RELAUNCHED_PROPERTY + "=true");
        if (sunJavaCommand.startsWith(classPath)) {
            cmd.add("-jar");
            cmd.add(classPath);
        } else {
            int space = sunJavaCommand.indexOf(' ');
            String mainClass = space < 0 ? sunJavaCommand : sunJavaCommand.substring(0, space);
            if (mainClass.endsWith(".jar")) {
                return null;
            }
            cmd.add("-cp");
            cmd.add(classPath);
            cmd.add(mainClass);
        }
        cmd.addAll(List.of(args));
        return cmd;
    }

    /** True when the caller already took a position on these flags, so the relaunch must not override it. */
    static boolean userManaged(List<String> vmArgs) {
        for (String arg : vmArgs) {
            if (arg.contains("UseCompactObjectHeaders") || arg.contains("AOTCache")) {
                return true;
            }
        }
        return false;
    }

    /** The AOT cache file beside the launched jar, or null if there is none (or the launch is not a jar). */
    static Path aotCacheNextTo(String classPath) {
        if (classPath == null || !classPath.endsWith(".jar")) {
            return null;
        }
        Path cache = Path.of(classPath).toAbsolutePath().resolveSibling(AOT_CACHE_FILE);
        return Files.isRegularFile(cache) ? cache : null;
    }

    private static boolean compactHeadersEnabled() {
        try {
            HotSpotDiagnosticMXBean hotspot = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            return Boolean.parseBoolean(hotspot.getVMOption("UseCompactObjectHeaders").getValue());
        } catch (Exception e) {
            return true;
        }
    }

    private static String javaExecutable() {
        return ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    }

    /** On parent shutdown, give the child time for its own graceful shutdown, then stop it if still running. */
    private static void stopChild(Process child) {
        try {
            if (!child.waitFor(CHILD_SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                child.destroy();
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            child.destroy();
        }
    }
}
