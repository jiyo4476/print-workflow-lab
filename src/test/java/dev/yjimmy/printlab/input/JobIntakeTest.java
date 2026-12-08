package dev.yjimmy.printlab.input;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import dev.yjimmy.printlab.testsupport.Symlinks;
import dev.yjimmy.printlab.workflow.Job;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class JobIntakeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void movesTheFileIntoANewJobsWorkFolder() throws Exception {
        Path root = tmp.getRoot().toPath();
        Path file = Files.writeString(Files.createDirectories(root.resolve("hot")).resolve("run.pdf"),
                "pdf");

        Job job = new JobIntake(root.resolve("work")).claim(file);

        assertFalse("gone from the hot folder", Files.exists(file));
        assertEquals("work dir", root.resolve("work").resolve(job.id()), job.workDir());
        assertEquals("input", job.workDir().resolve("run.pdf"), job.inputFile());
        assertEquals("content", "pdf", Files.readString(job.inputFile()));
    }

    @Test
    public void jobTicketMovesWithTheInput() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        Files.writeString(hot.resolve("other.pdf.jobprops"), "customer=OTHER");
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");

        Job job = new JobIntake(tmp.getRoot().toPath().resolve("work")).claim(file);

        assertEquals("ticket in the work folder", "customer=ACME",
                Files.readString(job.workDir().resolve("run.pdf.jobprops")));
        assertFalse("ticket gone from the hot folder", Files.exists(hot.resolve("run.pdf.jobprops")));
        assertTrue("another input's ticket stays", Files.exists(hot.resolve("other.pdf.jobprops")));
    }

    @Test
    public void ticketInAnyCaseMovesWithTheInputUnderItsUsualName() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Files.writeString(hot.resolve("run.pdf.JOBPROPS"), "customer=ACME");
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");

        Job job = new JobIntake(tmp.getRoot().toPath().resolve("work")).claim(file);

        assertEquals("ticket in the work folder", "customer=ACME",
                Files.readString(job.workDir().resolve("run.pdf.jobprops")));
        try (var left = Files.list(hot)) {
            assertThat(left).as("left in the hot folder").isEmpty();
        }
    }

    @Test
    public void claimForADeviceRecordsTheDevice() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");

        Job job = new JobIntake(tmp.getRoot().toPath().resolve("work")).claim(file, "pdf-in");

        assertEquals("inputDevice", "pdf-in", job.properties().get(JobIntake.INPUT_DEVICE));
    }

    @Test
    public void ticketThatCannotBeMovedFailsTheClaimAndLeavesBothFiles() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Path work = tmp.getRoot().toPath().resolve("work");
        Path ticket = Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");
        // Something already at the ticket's destination makes its move fail, as a lock would.
        Files.writeString(Files.createDirectories(work.resolve("job00001"))
                .resolve("run.pdf.jobprops"), "in the way");

        assertThrows(FileAlreadyExistsException.class,
                () -> new JobIntake(work, () -> "job00001").claim(file));

        assertEquals("input still in the hot folder", "pdf", Files.readString(file));
        assertEquals("ticket still in the hot folder", "customer=ACME", Files.readString(ticket));
    }

    @Test
    public void failedInputMovePutsTheTicketBack() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Path work = tmp.getRoot().toPath().resolve("work");
        Path ticket = Files.writeString(hot.resolve("missing.pdf.jobprops"), "customer=ACME");

        assertThrows(NoSuchFileException.class,
                () -> new JobIntake(work).claim(hot.resolve("missing.pdf")));

        assertEquals("ticket back in the hot folder", "customer=ACME", Files.readString(ticket));
        try (var left = Files.list(work)) {
            assertThat(left).as("job folders left behind").isEmpty();
        }
    }

    @Test
    public void unclaimPutsTheInputAndTicketBackAndRemovesTheWorkFolder() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");
        JobIntake intake = new JobIntake(tmp.getRoot().toPath().resolve("work"));
        Job job = intake.claim(file);

        intake.unclaim(job, hot);

        assertEquals("input back", "pdf", Files.readString(file));
        assertEquals("ticket back", "customer=ACME",
                Files.readString(hot.resolve("run.pdf.jobprops")));
        assertFalse("work folder removed", Files.exists(job.workDir()));
    }

    @Test
    public void unclaimGivesARenamedInputItsOwnNameBack() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Files.writeString(hot.resolve("job.json.jobprops"), "customer=ACME");
        Path renamed = Files.writeString(hot.resolve("job.json"), "mine");
        Path alreadyPrefixed = Files.writeString(hot.resolve("input-error.txt"), "also mine");
        JobIntake intake = new JobIntake(tmp.getRoot().toPath().resolve("work"));
        Job first = intake.claim(renamed);
        Job second = intake.claim(alreadyPrefixed);

        intake.unclaim(first, hot);
        intake.unclaim(second, hot);

        try (var back = Files.list(hot)) {
            assertThat(back.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("job.json", "job.json.jobprops", "input-error.txt");
        }
    }

    @Test
    public void unclaimMovesNothingWhenAnotherFileHasTakenTheName() throws Exception {
        Path hot = Files.createDirectories(tmp.getRoot().toPath().resolve("hot"));
        Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");
        JobIntake intake = new JobIntake(tmp.getRoot().toPath().resolve("work"));
        Job job = intake.claim(file);
        Files.writeString(file, "a newer file with no ticket");

        assertThrows(IOException.class, () -> intake.unclaim(job, hot));

        assertFalse("the new file must not get the old ticket",
                Files.exists(hot.resolve("run.pdf.jobprops")));
        assertEquals("input kept", "pdf", Files.readString(job.inputFile()));
    }

    @Test
    public void failedUnclaimPutsTheTicketBackSoThePairCanBeReturnedTogether() throws Exception {
        Path hot = tmp.newFolder("hot").toPath();
        Path original = Files.writeString(hot.resolve("run.pdf"), "pdf");
        Path ticket = Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        JobIntake intake = new JobIntake(tmp.newFolder("work").toPath());
        Job job = intake.claim(original);
        Files.delete(job.inputFile());

        assertThrows(NoSuchFileException.class, () -> intake.unclaim(job, hot));

        assertThat(ticket).doesNotExist();
        assertThat(job.workDir().resolve(ticket.getFileName())).hasContent("customer=ACME");
        Files.writeString(job.inputFile(), "pdf");
        intake.unclaim(job, hot);
        assertThat(original).hasContent("pdf");
        assertThat(ticket).hasContent("customer=ACME");
        assertThat(job.workDir()).doesNotExist();
    }

    @Test
    public void symlinkedInputIsRefusedAndLeftInTheHotFolder() throws Exception {
        Path root = tmp.getRoot().toPath();
        Path hot = Files.createDirectories(root.resolve("hot"));
        Path elsewhere = Files.writeString(root.resolve("elsewhere.pdf"), "not yours");
        Path link = Symlinks.createOrSkip(hot.resolve("run.pdf"), elsewhere);
        Path work = root.resolve("work");

        IOException e = assertThrows(IOException.class, () -> new JobIntake(work).claim(link));

        assertThat(e.getMessage()).contains("run.pdf", "link");
        assertTrue("link left in the hot folder", Files.isSymbolicLink(link));
        try (var left = Files.list(work)) {
            assertThat(left).as("job folders left behind").isEmpty();
        }
    }

    @Test
    public void symlinkedTicketIsRefusedAndBothFilesStay() throws Exception {
        Path root = tmp.getRoot().toPath();
        Path hot = Files.createDirectories(root.resolve("hot"));
        Path secret = Files.writeString(root.resolve("secret.env"), "DB_PASSWORD=hunter2");
        Path ticket = Symlinks.createOrSkip(hot.resolve("run.pdf.jobprops"), secret);
        Path file = Files.writeString(hot.resolve("run.pdf"), "pdf");
        Path work = root.resolve("work");

        IOException e = assertThrows(IOException.class, () -> new JobIntake(work).claim(file));

        assertThat(e.getMessage()).contains("run.pdf.jobprops", "link");
        assertEquals("input still in the hot folder", "pdf", Files.readString(file));
        assertTrue("ticket link still in the hot folder", Files.isSymbolicLink(ticket));
        try (var left = Files.list(work)) {
            assertThat(left).as("job folders left behind").isEmpty();
        }
    }

    @Test
    public void aTicketReplacedInTheHotFolderIsNotTakenBackIntoTheWorkFolder() throws Exception {
        Path hot = tmp.newFolder("hot").toPath();
        Path work = tmp.newFolder("work").toPath();
        Path returned = Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        String sent = JobIntake.digest(returned);
        // A producer drops a new ticket of the same name while the input is on its way back.
        Files.writeString(returned, "customer=OTHER");
        Path inWork = work.resolve("run.pdf.jobprops");

        assertThrows(IOException.class, () -> JobIntake.returnTicket(returned, inWork, sent));

        assertThat(returned).as("the new ticket stays for its own input").hasContent("customer=OTHER");
        assertThat(inWork).doesNotExist();
    }

    @Test
    public void theSameTicketIsTakenBackIntoTheWorkFolder() throws Exception {
        Path hot = tmp.newFolder("hot").toPath();
        Path returned = Files.writeString(hot.resolve("run.pdf.jobprops"), "customer=ACME");
        Path inWork = tmp.newFolder("work").toPath().resolve("run.pdf.jobprops");

        JobIntake.returnTicket(returned, inWork, JobIntake.digest(returned));

        assertThat(inWork).hasContent("customer=ACME");
        assertThat(returned).doesNotExist();
    }

    @Test
    public void aFailedMoveLeavesNoWorkFolderBehind() throws Exception {
        Path work = tmp.getRoot().toPath().resolve("work");
        Path missing = tmp.getRoot().toPath().resolve("missing.pdf");

        assertThrows(NoSuchFileException.class, () -> new JobIntake(work).claim(missing));

        assertTrue("work root exists", Files.isDirectory(work));
        try (var left = Files.list(work)) {
            assertThat(left).as("job folders left behind").isEmpty();
        }
    }
}
