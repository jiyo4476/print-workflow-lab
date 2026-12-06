package dev.yjimmy.printlab.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import dev.yjimmy.printlab.testsupport.Symlinks;
import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.workflow.Job;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SetJobPropsFromTextFileStepTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Job job;

    @Before
    public void newJob() throws Exception {
        Path root = tmp.getRoot().toPath();
        job = TestJobs.newJob(root, root.resolve("run.pdf"));
    }

    @Test
    public void setsJobPropertiesFromTheInputsTicket() throws Exception {
        ticket("run.pdf.jobprops", "customer=ACME Bank", "mailClass=first");

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertEquals("job properties, in order", List.of(Map.entry("inputFileName", "run.pdf"),
                Map.entry("customer", "ACME Bank"), Map.entry("mailClass", "first")),
                List.copyOf(job.properties().entrySet()));
    }

    @Test
    public void commentsBlankLinesAndSpacesAreIgnored() throws Exception {
        ticket("run.pdf.jobprops", "﻿# job ticket", "", "   customer =  ACME  ",
                "  # indented comment", "query=a=b");

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertEquals("customer", "ACME", job.properties().get("customer"));
        assertEquals("value keeps its '='", "a=b", job.properties().get("query"));
        assertThat(job.properties()).doesNotContainKeys("# job ticket", "");
    }

    @Test
    public void laterLineWinsAndOverridesExistingProperties() throws Exception {
        job.properties().put("priority", "normal");
        ticket("run.pdf.jobprops", "priority=rush", "copies=1", "copies=2");

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertEquals("priority", "rush", job.properties().get("priority"));
        assertEquals("copies", "2", job.properties().get("copies"));
    }

    @Test
    public void ticketCannotChangeWhatTheAppSetsAtIntake() throws Exception {
        job.properties().put("inputDevice", "pdf-statements");
        ticket("run.pdf.jobprops", "inputDevice=elsewhere", "inputFileName=other.pdf",
                "customer=ACME");

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertEquals("inputDevice", "pdf-statements", job.properties().get("inputDevice"));
        assertEquals("inputFileName", "run.pdf", job.properties().get("inputFileName"));
        assertEquals("other lines still apply", "ACME", job.properties().get("customer"));
    }

    @Test
    public void ticketCannotSetPropertiesTheAppSetsLater() throws Exception {
        // parentJobId would make an ordinary job look like a reprint (the AFP Reprint TLE, the
        // startup advice); the others would read as app-set values until a step replaced them.
        ticket("run.pdf.jobprops", "parentJobId=job-other", "outputDir=/etc",
                "documentCount=999", "totalPages=1", "documentBytes=0", "uncoveredPages=0",
                "customer=ACME");

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertThat(job.properties()).doesNotContainKeys("parentJobId", "outputDir",
                "documentCount", "totalPages", "documentBytes", "uncoveredPages");
        assertEquals("other lines still apply", "ACME", job.properties().get("customer"));
    }

    @Test
    public void controlCharactersFailTheJobWithoutQuotingTheLine() throws Exception {
        ticket("run.pdf.jobprops", "customer=ACME", "note=a\u0000b", "x=1");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of()).execute(job));

        assertEquals("message", "run.pdf.jobprops line 2 has a control character;"
                + " a ticket is plain text", e.getMessage());
        assertThat(job.properties()).doesNotContainKey("customer");
    }

    @Test
    public void tabsInsideAValueAreKept() throws Exception {
        ticket("run.pdf.jobprops", "note=a\tb");

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertEquals("note", "a\tb", job.properties().get("note"));
    }

    @Test
    public void missingTicketDoesNothing() throws Exception {
        Map<String, String> before = Map.copyOf(job.properties());

        new SetJobPropsFromTextFileStep(Map.of()).execute(job);

        assertEquals("job properties unchanged", before, job.properties());
    }

    @Test
    public void aTicketThatIsNotUtf8SaysSoByName() throws Exception {
        java.nio.file.Files.write(job.workDir().resolve("run.pdf.jobprops"),
                new byte[] {'c', '=', (byte) 0xE9});

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of()).execute(job));

        assertThat(e.getMessage()).contains("run.pdf.jobprops", "UTF-8");
    }

    @Test
    public void missingRequiredTicketFailsTheJob() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of("required", true)).execute(job));

        assertThat(e.getMessage()).contains("No job properties file 'run.pdf.jobprops'")
                .contains("before the input file");
    }

    @Test
    public void namedFileIsReadInsteadOfTheDefault() throws Exception {
        ticket("run.pdf.jobprops", "from=default");
        ticket("ticket.txt", "from=named");

        new SetJobPropsFromTextFileStep(Map.of("fileName", "ticket.txt")).execute(job);

        assertEquals("from", "named", job.properties().get("from"));
    }

    @Test
    public void lineWithoutEqualsFailsWithItsLineNumber() throws Exception {
        ticket("run.pdf.jobprops", "# ticket", "customer=ACME", "just some text");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of()).execute(job));

        assertEquals("message", "run.pdf.jobprops line 3 isn't name=value: 'just some text'", e.getMessage());
    }

    @Test
    public void overLongNamesAndValuesFailWithoutQuotingThem() {
        String huge = "x".repeat(5000);
        for (String line : List.of("note=" + huge, huge + "=v", huge)) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> SetJobPropsFromTextFileStep.parse(List.of("a=1", line), "run.jobprops"));

            assertThat(e.getMessage()).contains("run.jobprops line 2").hasSizeLessThan(300);
        }
    }

    @Test
    public void emptyNameFailsWithItsLineNumber() throws Exception {
        ticket("run.pdf.jobprops", " =value");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of()).execute(job));

        assertEquals("message", "run.pdf.jobprops line 1 has no property name before '='", e.getMessage());
    }

    @Test
    public void driveRelativeFileNameFailsAtLoadOnWindows() {
        // Only Windows has drive-relative paths: elsewhere "C:ticket.txt" is a plain file name.
        assumeTrue("Windows only", File.separatorChar == '\\');

        assertThat(assertThrows(IllegalArgumentException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of("fileName", "C:ticket.txt")))
                .getMessage()).contains("'fileName' must be a file name");
    }

    @Test
    public void badParamsFailAtLoad() {
        for (String name : new String[] {"../escape.txt", "sub/ticket.txt", "..", " "}) {
            assertThat(assertThrows(name, IllegalArgumentException.class,
                    () -> new SetJobPropsFromTextFileStep(Map.of("fileName", name))).getMessage())
                    .contains("'fileName' must be a file name");
        }
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of("required", "yes"))).getMessage())
                .contains("'required' must be true or false");
    }

    @Test
    public void ticketThatIsASymlinkFailsTheJobWithoutReadingIt() throws Exception {
        Path secret = Files.writeString(tmp.getRoot().toPath().resolve("secret.env"),
                "DB_PASSWORD=hunter2");
        Symlinks.createOrSkip(job.workDir().resolve("run.pdf.jobprops"), secret);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new SetJobPropsFromTextFileStep(Map.of()).execute(job));

        assertThat(e.getMessage()).contains("run.pdf.jobprops", "link").doesNotContain("hunter2");
        assertThat(job.properties()).doesNotContainKey("DB_PASSWORD");
    }

    private void ticket(String name, String... lines) throws Exception {
        Files.write(job.workDir().resolve(name), List.of(lines), StandardCharsets.UTF_8);
    }
}
