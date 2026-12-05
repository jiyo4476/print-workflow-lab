package dev.yjimmy.printlab.testsupport;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.datamatrix.DataMatrixReader;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

/** Reads back the Data Matrix symbol {@code AddBarcode} stamped on a PDF page. */
public final class Barcodes {

    private Barcodes() {
    }

    /**
     * Renders the page at 300 dpi and decodes the symbol inside the square box whose top-left
     * corner is ({@code x}, {@code y}) and whose side is {@code size}, all in points from the
     * top-left of the page. The crop is the dark pixels' bounds plus a two-module quiet zone: a
     * symbol smaller than its box, cropped to the whole box, left lopsided white space around
     * it, and ZXing's detector missed it there.
     */
    public static String decode(Path file, int pageIndex, double x, double y, double size)
            throws Exception {
        try (PDDocument pdf = Loader.loadPDF(file.toFile())) {
            BufferedImage page = new PDFRenderer(pdf).renderImageWithDPI(pageIndex, 300);
            double scale = 300.0 / 72;
            int boxLeft = (int) Math.round(x * scale);
            int boxTop = (int) Math.round(y * scale);
            int boxSide = (int) Math.round(size * scale);
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxX = -1;
            int maxY = -1;
            for (int py = boxTop; py < boxTop + boxSide; py++) {
                for (int px = boxLeft; px < boxLeft + boxSide; px++) {
                    if ((page.getRGB(px, py) & 0xFF) < 128) {
                        minX = Math.min(minX, px);
                        minY = Math.min(minY, py);
                        maxX = Math.max(maxX, px);
                        maxY = Math.max(maxY, py);
                    }
                }
            }
            if (maxX < 0) {
                throw new AssertionError("no dark pixels in the barcode box");
            }
            int quietZone = 24; // about two modules at this size and resolution
            int left = minX - quietZone;
            int top = minY - quietZone;
            int width = maxX - minX + 1 + 2 * quietZone;
            int height = maxY - minY + 1 + 2 * quietZone;
            int[] pixels = page.getRGB(left, top, width, height, null, 0, width);
            Result result = new DataMatrixReader().decode(new BinaryBitmap(
                    new HybridBinarizer(new RGBLuminanceSource(width, height, pixels))));
            return result.getText();
        }
    }
}
