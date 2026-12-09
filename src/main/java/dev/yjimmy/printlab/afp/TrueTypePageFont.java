package dev.yjimmy.printlab.afp;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.function.IntPredicate;

/**
 * A TrueType font mapped with an {@code MDR} ({@link DataObjectFont}), text in UTF-16BE. It is
 * either {@linkplain #embedded embedded}, so the print file carries the font file in its resource
 * group and prints anywhere, or {@linkplain #referenced referenced}, so the file is smaller and
 * the printer must have a font with that full name installed.
 *
 * <p>Every character of the text is checked against {@code covers} (the font's character map),
 * so text the font can't show fails at generation instead of printing as empty boxes.
 */
public final class TrueTypePageFont implements PageFont {

    /** The name token of the inline font resource. */
    public static final String RESOURCE_TOKEN = "TTF00001";

    private final String fullName;
    private final int pointSize;
    private final IntPredicate covers;
    /** The font file to embed; null when the font is only referenced. */
    private final byte[] program;

    private TrueTypePageFont(String fullName, int pointSize, IntPredicate covers, byte[] program) {
        this.fullName = Objects.requireNonNull(fullName, "fullName");
        this.pointSize = pointSize;
        this.covers = Objects.requireNonNull(covers, "covers");
        this.program = program;
        // Fail now, not on the first page, if the name or size can't be encoded.
        DataObjectFont.mapDataResource(fullName, 1, pointSize);
    }

    /** A font whose file {@code program} goes in the print file, mapped as {@code fullName}. */
    public static TrueTypePageFont embedded(String fullName, int pointSize, IntPredicate covers,
            byte[] program) {
        return new TrueTypePageFont(fullName, pointSize, covers,
                Objects.requireNonNull(program, "program").clone());
    }

    /** A font the printer must have installed under {@code fullName}. */
    public static TrueTypePageFont referenced(String fullName, int pointSize, IntPredicate covers) {
        return new TrueTypePageFont(fullName, pointSize, covers, null);
    }

    public String fullName() {
        return fullName;
    }

    public int pointSize() {
        return pointSize;
    }

    public boolean isEmbedded() {
        return program != null;
    }

    @Override
    public void writeResources(AfpWriter out) throws IOException {
        if (program == null) {
            return;
        }
        out.write(FieldType.BRG, new byte[0]);
        DataObjectFont.writeResource(out, RESOURCE_TOKEN, fullName, program);
        out.write(FieldType.ERG, new byte[0]);
    }

    @Override
    public FieldType mappingField() {
        return FieldType.MDR;
    }

    @Override
    public byte[] mappingData(int localId) {
        return DataObjectFont.mapDataResource(fullName, localId, pointSize);
    }

    @Override
    public byte[] encode(String text) {
        text.codePoints().filter(c -> !covers.test(c)).findFirst().ifPresent(c -> {
            throw new IllegalArgumentException(String.format(Locale.ROOT,
                    "the font %s has no glyph for U+%04X in %s", Ebcdic.quote(fullName), c,
                    Ebcdic.quote(text)));
        });
        return DataObjectFont.encode(text);
    }
}
