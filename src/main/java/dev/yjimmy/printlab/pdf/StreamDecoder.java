package dev.yjimmy.printlab.pdf;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Decodes a stream's data through the filters in its {@code /Filter} entry (ISO 32000-1, 7.4).
 *
 * <ul>
 *   <li>No {@code /Filter}: the data is returned as it is.</li>
 *   <li>{@code /FlateDecode} (zlib, RFC 1950) is decoded with {@link Inflater}. An array of
 *       filters is applied in order.</li>
 *   <li>Flate with a PNG {@code /Predictor} (10 to 15, in {@code /DecodeParms}) has the
 *       predictor undone afterwards by {@link PngPredictor}: cross-reference streams use one.</li>
 *   <li>Any other filter, or the TIFF predictor (2), throws {@link UnsupportedFilterException}:
 *       the stream can't be decoded, but the rest of the file is still readable.</li>
 * </ul>
 *
 * <p>Decoding stops with a {@link PdfFormatException} past {@code maxDecodedBytes}, so a small
 * stream that inflates to gigabytes can't exhaust memory.
 */
public final class StreamDecoder {

    /** The default limit on a decoded stream's size: 256 MiB. */
    public static final int DEFAULT_MAX_DECODED_BYTES = 256 * 1024 * 1024;

    private final Function<PdfReference, PdfObject> resolver;
    private final int maxDecodedBytes;

    /** A decoder for streams whose {@code /Filter} and {@code /DecodeParms} are direct objects. */
    public StreamDecoder() {
        this(ref -> {
            throw new IllegalStateException("no cross-reference table to resolve " + ref);
        }, DEFAULT_MAX_DECODED_BYTES);
    }

    /**
     * @param resolver looks up a {@code /Filter} or {@code /DecodeParms} that is a reference
     * @param maxDecodedBytes the most bytes one stream may decode to
     */
    public StreamDecoder(Function<PdfReference, PdfObject> resolver, int maxDecodedBytes) {
        this.resolver = resolver;
        this.maxDecodedBytes = maxDecodedBytes;
    }

    /** The stream's filter names, without slashes, in the order they're applied; empty if none. */
    public List<String> filters(PdfStream stream) {
        PdfObject filter = resolve(stream.dictionary().get("Filter"));
        List<String> names = new ArrayList<>();
        if (filter instanceof PdfName name) {
            names.add(name.name());
        } else if (filter instanceof PdfArray array) {
            for (PdfObject item : array.items()) {
                if (!(resolve(item) instanceof PdfName name)) {
                    throw new PdfFormatException(stream.dataOffset(),
                            "/Filter array must hold names, found " + item);
                }
                names.add(name.name());
            }
        } else if (filter != null) {
            throw new PdfFormatException(stream.dataOffset(),
                    "/Filter must be a name or an array of names, found " + filter);
        }
        return names;
    }

    /**
     * The stream's data with every filter undone.
     *
     * @throws UnsupportedFilterException if a filter isn't one this decoder knows
     * @throws PdfFormatException if the data is corrupt or decodes past the size limit
     */
    public byte[] decode(PdfStream stream) {
        List<String> filters = filters(stream);
        byte[] data = stream.data();
        for (int i = 0; i < filters.size(); i++) {
            String filter = filters.get(i);
            if (!filter.equals("FlateDecode")) {
                throw new UnsupportedFilterException(filter,
                        new PdfName(filter) + " is not supported; only /FlateDecode is decoded");
            }
            PdfDictionary parameters = parameters(stream, i);
            int predictor = number(parameters, "Predictor", 1);
            if (predictor != 1 && (predictor < 10 || predictor > 15)) {
                throw new UnsupportedFilterException(filter, "/FlateDecode with /Predictor "
                        + predictor + " is not supported; only PNG predictors (10 to 15) are");
            }
            data = inflate(data, stream.dataOffset());
            if (predictor >= 10) {
                try {
                    data = PngPredictor.decode(data, number(parameters, "Colors", 1),
                            number(parameters, "BitsPerComponent", 8), number(parameters, "Columns", 1));
                } catch (IllegalArgumentException e) {
                    throw new PdfFormatException(stream.dataOffset(), "PNG predictor: " + e.getMessage());
                }
            }
        }
        return data;
    }

    /** The {@code /DecodeParms} for filter {@code index}: a dictionary, or one in an array. */
    private PdfDictionary parameters(PdfStream stream, int index) {
        PdfObject parameters = resolve(stream.dictionary().get("DecodeParms"));
        if (parameters instanceof PdfDictionary single && single.get("Predictor") != null
                && filters(stream).size() > 1) {
            throw new UnsupportedFilterException("FlateDecode", "several filters with one /DecodeParms"
                    + " dictionary, not an array, don't say which one it is for");
        }
        if (parameters instanceof PdfArray array) {
            parameters = index < array.size() ? resolve(array.get(index)) : null;
        }
        return parameters instanceof PdfDictionary dictionary ? dictionary : PdfDictionary.of();
    }

    /** An integer parameter, its default if absent; a real or huge value can't be valid. */
    private int number(PdfDictionary parameters, String key, int defaultValue) {
        PdfObject value = resolve(parameters.get(key));
        if (value instanceof PdfNumber n) {
            return n.isInt() ? n.intValue() : Integer.MAX_VALUE;
        }
        return defaultValue;
    }

    private PdfObject resolve(PdfObject object) {
        return object instanceof PdfReference ref ? resolver.apply(ref) : object;
    }

    private byte[] inflate(byte[] compressed, long offset) {
        Inflater inflater = new Inflater();
        inflater.setInput(compressed);
        // A first guess at the size, never past the limit (long, so a huge input can't overflow it).
        ByteArrayOutputStream out = new ByteArrayOutputStream(
                (int) Math.min(maxDecodedBytes, Math.max(64, compressed.length * 3L)));
        byte[] buffer = new byte[8192];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw new PdfFormatException(offset, "Flate data ends before the compressed stream"
                            + " does (" + compressed.length + " bytes, " + out.size() + " decoded)");
                }
                if (n > maxDecodedBytes - out.size()) {
                    throw new PdfFormatException(offset,
                            "stream decodes to more than " + maxDecodedBytes + " bytes");
                }
                out.write(buffer, 0, n);
            }
        } catch (DataFormatException e) {
            throw new PdfFormatException(offset, "bad Flate data: " + e.getMessage());
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }
}
