package dev.yjimmy.printlab.afp;

/**
 * The FOCA coded font this project has always written: code page {@value PageBuilder#CODE_PAGE}
 * and character set {@value PageBuilder#CHARACTER_SET}, mapped with an {@code MCF}, text in
 * EBCDIC (IBM037). Nothing is embedded: the printer supplies the font.
 */
public final class CodedPageFont implements PageFont {

    public static final CodedPageFont INSTANCE = new CodedPageFont();

    private CodedPageFont() {}

    @Override
    public void writeResources(AfpWriter out) {
        // A coded font is resident in the printer or its font library.
    }

    @Override
    public FieldType mappingField() {
        return FieldType.MCF;
    }

    @Override
    public byte[] mappingData(int localId) {
        return PageBuilder.mapCodedFont(localId);
    }

    @Override
    public byte[] encode(String text) {
        return Ebcdic.encodeStrict(text, Ebcdic.IBM037);
    }
}
