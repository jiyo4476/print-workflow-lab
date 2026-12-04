package dev.yjimmy.printlab.input;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.workflow.Job;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IntakeEdgeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void anInputNamedLikeTheAppsOwnFilesIsRenamedWithItsTicket() throws Exception {
        Path hot = tmp.newFolder("hot").toPath();
        JobIntake intake = new JobIntake(tmp.newFolder("work").toPath());
        for (String name : List.of("error.txt", "JOB.json")) {
            Path file = Files.writeString(hot.resolve(name), "data");
            Files.writeString(hot.resolve(name + ".jobprops"), "a=b");
            Job job = intake.claim(file);
            assertThat(job.inputFile().getFileName().toString()).isEqualTo("input-" + name);
            assertThat(job.workDir().resolve("input-" + name + ".jobprops")).exists();
        }
    }

    @Test
    public void aFileThatKeepsGrowingDoesNotBlockTheOthers() throws Exception {
        Path hot = tmp.newFolder("hot").toPath();
        Files.writeString(hot.resolve("a-growing.pdf"), "x");
        Files.writeString(hot.resolve("b.pdf"), "x");
        List<String> picked = new ArrayList<>();
        HotFolderWatcher watcher = new HotFolderWatcher(hot, "*.pdf",
                file -> picked.add(file.getFileName().toString()), Duration.ofMillis(1),
                Duration.ofSeconds(1));
        AtomicLong size = new AtomicLong();
        watcher.sizeOf(file -> file.getFileName().toString().startsWith("a-")
                ? size.incrementAndGet() : 1, 5);
        watcher.scan();
        assertThat(picked).containsExactly("b.pdf");
        assertThat(watcher.failing()).containsExactly(hot.resolve("a-growing.pdf"));
    }

    @Test
    public void aGlobThatIsOnlyInvalidInLowerCaseFailsAtStartup() throws Exception {
        Path workflow = tmp.newFile("w.yaml").toPath();
        InputDevice device = new InputDevice("d", tmp.newFolder("in").toPath(), "[Z-a]", workflow);
        assertThatThrownBy(() -> InputDeviceConfig.validate(List.of(device)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid glob");
    }
}
