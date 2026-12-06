package dev.yjimmy.printlab.steps;

import dev.yjimmy.printlab.afp.AfpReprintMark;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.Step;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/**
 * Marks every document in the job as a reprint (PRD-15). PDF pages get the mark drawn on them;
 * AFP documents get a {@code Reprint} TLE and a presentation text object on each page (see
 * {@link AfpReprintMark}). Each marked document is written to a new file in the job's work folder,
 * so an original is never written over.
 *
 * <p>A document already marked (the {@value #MARKED} property) is left alone, so a rerun doesn't
 * mark it twice. The job must record the job it reprints ({@code parentJobId}), which the AFP
 * TLE holds.
 *
 * <p>Params: {@code text} (default {@code REPRINT}); {@code size} in points for the PDF mark
 * (default 12); {@code position} as {@code [x, y]} in inches from the top-left of the page. Left
 * out, the position is right-aligned, {@value AfpReprintMark#DEFAULT_TOP_INCHES} inch from the
 * top, except for AFP pages with {@code mark: overlay}, where it is 1 inch in from the top-left
 * corner.
 * {@code mark} picks how AFP pages are marked: {@code text} (default, PRD-15) or {@code overlay}
 * (PRD-21, a page overlay defined once in the document). It doesn't change PDF marks.
 *
 * <p>A {@code position} must be finite. A mark whose start point falls off a page fails the job
 * ("falls off the page") rather than drawing where nobody can see it, and no marked copy is kept.
 * PDF and AFP apply the same kind of rule (AFP rounds to its page units first). The text's width
 * isn't checked. The default PDF position doesn't fit a page narrower than
 * {@value AfpReprintMark#RIGHT_MARGIN_INCHES} inches, so such a page fails the job too.
 */
public final class MarkReprintStep implements Step {

    /**
     * The document property set once its pages carry the mark. {@code ReprintService} leaves it
     * out of a child's copied properties, so a value from the file (a TLE or DPM key of that
     * name) can't stop the mark.
     */
    public static final String MARKED = "reprintMarked";
    /** The job property a reprint records the job it reprints under. */
    static final String PARENT = "parentJobId";

    private static final double POINTS_PER_INCH = 72;

    private final String text;
    private final double size;
    private final AfpReprintMark.Position pdfPosition;
    private final AfpReprintMark.Position afpPosition;
    private final AfpReprintMark.Style style;

    public MarkReprintStep(Map<String, Object> rawParams) {
        Params params = new Params(rawParams);
        this.text = params.string("text", "REPRINT");
        this.size = params.number("size", 12);
        if (size <= 0) {
            throw new IllegalArgumentException("Step param 'size' must be positive");
        }
        this.style = style(params.string("mark", "text"));
        List<String> items = params.optionalStringList("position");
        if (items.isEmpty()) {
            this.pdfPosition = AfpReprintMark.Position.DEFAULT;
            this.afpPosition = style == AfpReprintMark.Style.OVERLAY
                    ? AfpReprintMark.Position.OVERLAY_DEFAULT
                    : AfpReprintMark.Position.DEFAULT;
            return;
        }
        if (items.size() != 2) {
            throw new IllegalArgumentException(
                    "Step param 'position' must be [x, y] in inches from the top-left");
        }
        double x = inches(items.get(0));
        double y = inches(items.get(1));
        if (x < 0 || y < 0) {
            throw new IllegalArgumentException("Step param 'position' must not be negative");
        }
        this.pdfPosition = new AfpReprintMark.Position(x, y);
        this.afpPosition = pdfPosition;
    }

    private static AfpReprintMark.Style style(String mark) {
        return switch (mark) {
            case "text" -> AfpReprintMark.Style.TEXT;
            case "overlay" -> AfpReprintMark.Style.OVERLAY;
            default -> throw new IllegalArgumentException(
                    "Step param 'mark' must be 'text' or 'overlay', not '" + mark + "'");
        };
    }

    private static double inches(String item) {
        double value;
        try {
            value = Double.parseDouble(item);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "Step param 'position' must be numbers in inches, not '" + item + "'");
        }
        // parseDouble accepts "NaN" and "Infinity", which no page position can be.
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(
                    "Step param 'position' must be finite numbers in inches, not '" + item + "'");
        }
        return value;
    }

    @Override
    public boolean resumable() {
        return true;
    }

    @Override
    public void execute(Job job) throws IOException {
        // Mark everything first, then swap the marked copies in, so a failure leaves the job's
        // documents as they were.
        List<Document> marked = new ArrayList<>();
        List<Path> written = new ArrayList<>();
        try {
            for (Document doc : job.documents()) {
                marked.add(mark(job, doc, written));
            }
        } catch (IOException | RuntimeException e) {
            delete(written, e);
            throw e;
        }
        List<Document> documents = job.documents();
        for (int i = 0; i < documents.size(); i++) {
            documents.set(i, marked.get(i));
        }
    }

    /** Deletes the copies a failed run wrote; a delete that fails never hides why it failed. */
    private static void delete(List<Path> files, Exception cause) {
        for (Path file : files) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                cause.addSuppressed(e);
            }
        }
    }

    /** Marks one document, adding the file it creates to {@code written} before filling it. */
    private Document mark(Job job, Document doc, List<Path> written) throws IOException {
        if (doc.property(MARKED) != null) {
            return doc;
        }
        String extension = extension(doc.file());
        if (!extension.equals(".pdf") && !extension.equals(".afp")) {
            throw new IllegalStateException("Document " + doc.sequence()
                    + " is neither PDF nor AFP, so it has no reprint mark");
        }
        Path dir = job.workDir().resolve("reprint");
        Files.createDirectories(dir);
        Path out = Files.createTempFile(dir, String.format("%05d-", doc.sequence()), extension);
        written.add(out);
        if (extension.equals(".pdf")) {
            markPdf(doc, out);
        } else {
            markAfp(job, doc, out);
        }
        Document result = new Document(doc.sequence(), out, doc.properties(), doc.inputSequence());
        result.properties().put(MARKED, "yes");
        return result;
    }

    private void markPdf(Document doc, Path out) throws IOException {
        try (PDDocument pdf = Loader.loadPDF(doc.file().toFile())) {
            // Check every page before drawing on any, so a bad position changes nothing.
            int number = 0;
            for (PDPage page : pdf.getPages()) {
                number++;
                double[] origin = originFromTopLeft(page.getCropBox());
                PDRectangle box = page.getCropBox();
                if (origin[0] < 0 || origin[0] >= box.getWidth()
                        || origin[1] < 0 || origin[1] >= box.getHeight()) {
                    // Only the default has no x, and then there is no configured value to blame.
                    String where = pdfPosition.x() == null ? "the default position" : "position";
                    throw new IllegalStateException("the reprint mark on page " + number
                            + " of document " + doc.sequence() + " at " + where + " ("
                            + origin[0] / POINTS_PER_INCH + ", " + origin[1] / POINTS_PER_INCH
                            + ") inches falls off the page");
                }
            }
            for (PDPage page : pdf.getPages()) {
                stampPdf(pdf, page);
            }
            pdf.save(out.toFile());
        }
    }

    /** The mark's x and y in points from the top-left corner of the page's crop box. */
    private double[] originFromTopLeft(PDRectangle box) {
        double xInches = pdfPosition.x() != null ? pdfPosition.x()
                : box.getWidth() / POINTS_PER_INCH - AfpReprintMark.RIGHT_MARGIN_INCHES;
        return new double[] {xInches * POINTS_PER_INCH, pdfPosition.y() * POINTS_PER_INCH};
    }

    /** Draws the mark on one PDF page, at the configured position from its top-left corner. */
    private void stampPdf(PDDocument pdf, PDPage page) throws IOException {
        PDRectangle box = page.getCropBox();
        double[] origin = originFromTopLeft(box);
        // PDF's origin is bottom-left; the position is measured from the top-left.
        double left = box.getLowerLeftX() + origin[0];
        double baseline = box.getUpperRightY() - origin[1] - size;
        try (PDPageContentStream content = new PDPageContentStream(pdf, page,
                PDPageContentStream.AppendMode.APPEND, true, true)) {
            content.beginText();
            content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD),
                    (float) size);
            content.setNonStrokingColor(0f);
            content.newLineAtOffset((float) left, (float) baseline);
            content.showText(text);
            content.endText();
        }
    }

    private void markAfp(Job job, Document doc, Path out) throws IOException {
        String parent = job.properties().get(PARENT);
        if (parent == null) {
            throw new IllegalStateException("job " + job.id() + " records no parent job, so its"
                    + " AFP reprint has no Reprint TLE to carry");
        }
        try (InputStream in = new BufferedInputStream(Files.newInputStream(doc.file()));
             OutputStream out2 = new BufferedOutputStream(Files.newOutputStream(out))) {
            AfpReprintMark.mark(in, out2, parent, text, afpPosition, style);
        }
    }

    /** The lower-case extension with its dot, or an empty string if there is none. */
    private static String extension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
    }
}
