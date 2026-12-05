package dev.yjimmy.printlab.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WorkRootLockTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void aHeldLockCannotBeTakenAgainUntilItIsReleased() throws Exception {
        Path work = folder.getRoot().toPath().resolve("work");

        try (WorkRootLock first = WorkRootLock.tryAcquire(work)) {
            assertThat(first).isNotNull();
            assertThat(WorkRootLock.tryAcquire(work)).isNull();
            assertThat(WorkRootLock.acquireForStartup(work)).isNull();
        }
        try (WorkRootLock again = WorkRootLock.tryAcquire(work)) {
            assertThat(again).isNotNull();
        }
    }

    @Test
    public void takingTheLockCreatesTheWorkRoot() throws Exception {
        Path work = folder.getRoot().toPath().resolve("new").resolve("work");

        try (WorkRootLock lock = WorkRootLock.acquireForStartup(work)) {
            assertThat(lock).isNotNull();
            assertThat(work.resolve(WorkRootLock.FILE_NAME)).isRegularFile();
        }
    }

    @Test
    public void aWorkRootThatIsAFileCannotBeLockedAndIsReportedAsNull() throws Exception {
        Path notAFolder = Files.writeString(folder.getRoot().toPath().resolve("work"), "x");

        assertThat(WorkRootLock.acquireForStartup(notAFolder)).isNull();
    }
}
