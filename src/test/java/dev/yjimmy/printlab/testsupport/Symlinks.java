package dev.yjimmy.printlab.testsupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;

/** Symbolic links for tests, which skip themselves where the process can't make one. */
public final class Symlinks {

    private Symlinks() {
    }

    /**
     * Creates {@code link} pointing at {@code target}, or skips the test when this process can't.
     * Windows only lets a process make symlinks when it is elevated or Developer Mode is on. An
     * elevated process always can, so a failure there is a real failure. Otherwise the test is
     * skipped, and the reason is reported with it. Linux and macOS always can.
     */
    public static Path createOrSkip(Path link, Path target) throws IOException,
            InterruptedException {
        try {
            return Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            if (!isWindows() || isAdministrator()) {
                throw e;
            }
            Assume.assumeNoException("skipped: this process is not Administrator and cannot "
                    + "create symlinks (turn on Developer Mode or run elevated)", e);
            throw new AssertionError("unreachable", e);
        }
    }

    /** True on Windows when this process runs elevated; always false elsewhere. */
    public static boolean isAdministrator() throws IOException, InterruptedException {
        if (!isWindows()) {
            return false;
        }
        Process net = new ProcessBuilder("net", "session")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        if (!net.waitFor(10, TimeUnit.SECONDS)) {
            net.destroyForcibly();
            return false;
        }
        return net.exitValue() == 0;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}
