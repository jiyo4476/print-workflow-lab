package dev.yjimmy.printlab.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.testsupport.TestJobs;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class JobSummaryRetryTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void aReaderHoldingTheSummaryOpenOnlyDelaysTheReplacement() throws Exception {
        Path input = Files.writeString(folder.newFile("in.pdf").toPath(), "x");
        Job job = TestJobs.newJob(folder.getRoot().toPath(), input);
        AtomicInteger attempts = new AtomicInteger();
        JobSummaryWriter writer = new JobSummaryWriter((from, to) -> {
            if (attempts.incrementAndGet() < 3) {
                throw new AccessDeniedException(to.toString());
            }
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        });
        assertThat(writer.write(job)).exists();
        assertThat(attempts).hasValue(3);

        JobSummaryWriter held = new JobSummaryWriter((from, to) -> {
            throw new AccessDeniedException(to.toString());
        });
        assertThatThrownBy(() -> held.write(job)).isInstanceOf(AccessDeniedException.class);
    }
}
