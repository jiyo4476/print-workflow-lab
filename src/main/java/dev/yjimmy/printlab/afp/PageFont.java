package dev.yjimmy.printlab.afp;

import java.io.IOException;

/**
 * The one font a generated page's text is in: how the print file carries it, how a page's
 * environment group maps it, and how text in it is encoded. There are two:
 * <ul>
 *   <li>{@link CodedPageFont}: a FOCA coded font, mapped by code page and character set name
 *   with an {@code MCF}, text in EBCDIC. The printer supplies the font.</li>
 *   <li>{@link TrueTypePageFont}: a TrueType font, mapped by full font name with an {@code MDR},
 *   text in UTF-16BE, either embedded in the print file's resource group or only referenced.</li>
 * </ul>
 */
public interface PageFont {

    /**
     * Writes what the font needs at print file level, before the {@code BDT}: an inline resource
     * group for an embedded font, nothing otherwise.
     */
    void writeResources(AfpWriter out) throws IOException;

    /** The environment group field that maps the font: {@code MCF} or {@code MDR}. */
    FieldType mappingField();

    /** That field's data, mapping the font under {@code localId}. */
    byte[] mappingData(int localId);

    /**
     * {@code text} in the font's encoding, for a PTOCA TRN.
     *
     * @throws IllegalArgumentException if the font can't show a character of it
     */
    byte[] encode(String text);
}
