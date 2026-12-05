package dev.yjimmy.printlab.steps;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;

/**
 * Copies a page into another document without what it points back to.
 *
 * <p>PDFBox's {@code importPage} copies the page's dictionary as it is, and everything the
 * dictionary refers to comes with it when the new document is saved. Some entries of a page refer
 * to the rest of the <em>source</em> file:
 * <ul>
 *   <li>{@code /DPart}: a PDF/VT page's node in the document-part tree, whose {@code /Parent}
 *       chain leads to the whole tree, with every other document's index values (names, account
 *       numbers, zips) and a reference to every other page;</li>
 *   <li>{@code /B}: the page's article beads, threaded through pages elsewhere in the file;</li>
 *   <li>{@code /PieceInfo}: private data of the application that wrote the file;</li>
 *   <li>link annotations, whose {@code /Dest} or action names another page. They draw nothing on
 *       paper.</li>
 * </ul>
 * Anything else the page leads to is then walked: an annotation's {@code /P} is pointed at the
 * copy, a {@code /Parent} below the page (a form widget's field, whose other widgets sit on
 * other pages) is cut, and any other entry or array that names another page is removed.
 * Left in, each output document would carry copies of the other documents' pages and index
 * values, which for a mailing run means every customer's PDF holding every other customer's name
 * and address, and an output that grows with the square of the run.
 */
final class PdfPages {

    private static final COSName[] BACK_POINTERS = {
        COSName.getPDFName("DPart"), COSName.getPDFName("B"), COSName.getPDFName("PieceInfo"),
    };

    private PdfPages() {
    }

    /** Imports {@code page} into {@code target}, minus the entries that point into its source. */
    static PDPage importPage(PDDocument target, PDPage page) throws IOException {
        PDPage imported = target.importPage(page);
        COSDictionary dictionary = imported.getCOSObject();
        for (COSName key : BACK_POINTERS) {
            dictionary.removeItem(key);
        }
        dropLinkAnnotations(imported);
        cutPathsToOtherPages(dictionary);
        return imported;
    }

    /**
     * Walks everything {@code page} refers to and removes each way to reach another page or the
     * source's page tree, so a save writes this page alone. The page's own {@code /Parent} is
     * left: the target document set it.
     */
    private static void cutPathsToOtherPages(COSDictionary page) {
        Set<COSBase> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(page);
        Deque<COSBase> todo = new ArrayDeque<>();
        for (COSName key : List.copyOf(page.keySet())) {
            if (!COSName.PARENT.equals(key)) {
                todo.push(page.getItem(key));
            }
        }
        while (!todo.isEmpty()) {
            COSBase next = resolve(todo.pop());
            if (next == null || !seen.add(next)) {
                continue;
            }
            if (next instanceof COSDictionary dictionary) {
                for (COSName key : List.copyOf(dictionary.keySet())) {
                    COSBase value = resolve(dictionary.getItem(key));
                    if (COSName.PARENT.equals(key)) {
                        dictionary.removeItem(key);
                    } else if (isPageNode(value)) {
                        if (COSName.P.equals(key)) {
                            dictionary.setItem(key, page);
                        } else {
                            dictionary.removeItem(key);
                        }
                    } else if (value instanceof COSArray array && namesAPage(array)) {
                        dictionary.removeItem(key);
                    } else {
                        todo.push(value);
                    }
                }
            } else if (next instanceof COSArray array) {
                for (int i = array.size() - 1; i >= 0; i--) {
                    COSBase value = resolve(array.get(i));
                    if (isPageNode(value) && value != page) {
                        array.remove(i);
                    } else {
                        todo.push(value);
                    }
                }
            }
        }
    }

    private static COSBase resolve(COSBase value) {
        return value instanceof COSObject object ? object.getObject() : value;
    }

    private static boolean namesAPage(COSArray array) {
        for (int i = 0; i < array.size(); i++) {
            if (isPageNode(resolve(array.get(i)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPageNode(COSBase value) {
        return value instanceof COSDictionary dictionary
                && (COSName.PAGE.equals(dictionary.getCOSName(COSName.TYPE))
                        || COSName.PAGES.equals(dictionary.getCOSName(COSName.TYPE)));
    }

    private static void dropLinkAnnotations(PDPage imported) {
        List<PDAnnotation> annotations;
        try {
            annotations = imported.getAnnotations();
        } catch (IOException | RuntimeException e) {
            return; // unreadable annotations are copied as they were
        }
        List<PDAnnotation> kept = new ArrayList<>(annotations);
        if (kept.removeIf(annotation -> annotation instanceof PDAnnotationLink)) {
            imported.setAnnotations(kept);
        }
    }
}
