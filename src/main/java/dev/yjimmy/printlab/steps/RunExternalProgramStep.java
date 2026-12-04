package dev.yjimmy.printlab.steps;

import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.Step;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs an external command as a workflow step. A non-zero exit code or a timeout fails the job.
 *
 * <p>Arguments may use {@code ${jobId}}, {@code ${workDir}} and {@code ${inputFile}}. The command
 * runs in the job's work directory; its output is written to {@code external-<step>.log} there.
 * The same values are in the environment as {@code PRINTLAB_JOB_ID}, {@code PRINTLAB_WORK_DIR}
 * and {@code PRINTLAB_INPUT_FILE}. Standard input is empty.
 *
 * <p>The input's name is chosen by whoever submits the job, and a shell or batch file reads its
 * arguments as commands. So when the program is one ({@code .bat}, {@code .cmd}, {@code cmd},
 * {@code sh}, {@code bash}, PowerShell, ...), only {@code ${jobId}} may be used: a command with
 * {@code ${inputFile}} or {@code ${workDir}} is rejected when the workflow loads. A script reads
 * the environment variable instead, quoted as its shell needs: {@code $env:PRINTLAB_INPUT_FILE}
 * in PowerShell, {@code "$PRINTLAB_INPUT_FILE"} in sh and bash, and
 * {@code "%PRINTLAB_INPUT_FILE%"} in cmd and batch files, where leaving out the quotes still
 * runs a name's commands. A shell started through another program ({@code env bash}) is not
 * recognized.
 */
public final class RunExternalProgramStep implements Step {

    private static final Logger log = LoggerFactory.getLogger(RunExternalProgramStep.class);

    private final List<String> command;
    private final int timeoutSeconds;

    public RunExternalProgramStep(Map<String, Object> rawParams) {
        Params params = new Params(rawParams);
        this.command = params.stringList("command");
        this.timeoutSeconds = params.integer("timeoutSeconds", 60);
        if (isShell(command.get(0))) {
            refusePaths();
        }
    }

    @Override
    public void execute(Job job) throws Exception {
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("jobId", job.id());
        variables.put("workDir", job.workDir().toString());
        variables.put("inputFile", job.inputFile().toString());
        List<String> resolved = command.stream().map(arg -> substitute(arg, variables)).toList();

        Path logFile = job.workDir().resolve("external-" + job.currentStep() + ".log");
        ProcessBuilder builder = new ProcessBuilder(resolved)
                .directory(job.workDir().toFile())
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile());
        builder.environment().put("PRINTLAB_JOB_ID", job.id());
        builder.environment().put("PRINTLAB_WORK_DIR", job.workDir().toString());
        builder.environment().put("PRINTLAB_INPUT_FILE", job.inputFile().toString());
        Process process = builder.start();
        // Nothing is ever written to it: a program that reads sees the end, not a hang.
        process.getOutputStream().close();

        boolean finished;
        try {
            finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            // Don't leave the program running after the job has given up on it.
            stop(process);
            throw e;
        }
        if (!finished) {
            stop(process);
            throw new IllegalStateException("Timed out after " + timeoutSeconds + "s: " + resolved);
        }
        int exit = process.exitValue();
        log.info("{} external command exited {}", job.id(), exit);
        if (exit != 0) {
            throw new IllegalStateException("Exit code " + exit + " from " + resolved
                    + " (see " + logFile.getFileName() + ")");
        }
    }

    /** Programs that parse their arguments as commands. */
    private static final Set<String> SHELLS = Set.of(
            "cmd", "sh", "bash", "zsh", "dash", "ksh", "powershell", "pwsh", "wsl");

    private static boolean isShell(String program) {
        String name = program.substring(
                Math.max(program.lastIndexOf('/'), program.lastIndexOf('\\')) + 1)
                .toLowerCase(Locale.ROOT).strip();
        if (name.endsWith(".bat") || name.endsWith(".cmd")) {
            return true;
        }
        return SHELLS.contains(name.endsWith(".exe") ? name.substring(0, name.length() - 4) : name);
    }

    /** Rejects a shell command that would have a path put into the text the shell parses. */
    private void refusePaths() {
        refusePlaceholder("${inputFile}", "PRINTLAB_INPUT_FILE");
        refusePlaceholder("${workDir}", "PRINTLAB_WORK_DIR");
    }

    private void refusePlaceholder(String placeholder, String variable) {
        if (command.stream().anyMatch(arg -> arg.contains(placeholder))) {
            throw new IllegalArgumentException("'" + command.get(0) + "' is a shell or batch"
                    + " file, so its command can't use " + placeholder + ", which could run as a"
                    + " command; have the script read the " + variable
                    + " environment variable, quoted");
        }
    }

    /** One pass, so text put in by one value is never expanded as another placeholder. */
    private static String substitute(String arg, Map<String, String> variables) {
        return PLACEHOLDER.matcher(arg).replaceAll(
                m -> Matcher.quoteReplacement(variables.get(m.group(1))));
    }

    private static final Pattern PLACEHOLDER =
            Pattern.compile("\\$\\{(jobId|workDir|inputFile)}");

    /** How long to wait for a killed program to be gone. */
    private static final long KILL_WAIT_SECONDS = 10;

    /**
     * Kills the program and anything it started (a shell's child, say): killing only the
     * process itself would leave its children running. Then waits for them to exit: killing is
     * asynchronous, and on Windows a dying process still holds its files, so the input couldn't
     * be moved to the error folder.
     */
    private static void stop(Process process) {
        List<ProcessHandle> all = new ArrayList<>(process.descendants().toList());
        all.add(process.toHandle());
        all.forEach(ProcessHandle::destroyForcibly);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_WAIT_SECONDS);
        boolean interrupted = false;
        for (ProcessHandle handle : all) {
            while (handle.isAlive()) {
                try {
                    handle.onExit().get(Math.max(1, deadline - System.nanoTime()),
                            TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException | TimeoutException e) {
                    log.warn("Process {} did not exit after being killed: {}", handle.pid(),
                            e.toString());
                    break;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
