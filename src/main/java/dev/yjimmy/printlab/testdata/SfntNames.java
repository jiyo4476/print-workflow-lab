package dev.yjimmy.printlab.testdata;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Rewrites the full font name (name ID 4) of a TrueType or OpenType font file, the name an AFP
 * MDR and BRS refer to the font by. fontbox's {@code TTFSubsetter.setPrefix} tags only the
 * PostScript name (ID 6), so an embedded subset named {@code ABCDEF+Liberation Sans} in the AFP
 * would still call itself {@code Liberation Sans} inside; this makes the two agree.
 *
 * <p>Every other table is copied unchanged. The file is reassembled with the tables in their
 * directory order, each starting on a 4-byte boundary, with every table checksum recomputed and
 * {@code head.checkSumAdjustment} set so the whole file sums to {@code 0xB1B0AFBA} (OpenType
 * specification, "The table directory" and "head"). Only a format 0 name table is rewritten,
 * which is what {@code TTFSubsetter} writes.
 */
final class SfntNames {

    static final int FULL_FONT_NAME = 4;
    private static final int TABLE_DIRECTORY = 12;
    private static final int TABLE_RECORD = 16;
    private static final int NAME_RECORD = 12;
    private static final long CHECKSUM_MAGIC = 0xB1B0AFBAL;
    /** Where {@code checkSumAdjustment} sits in the head table. */
    private static final int HEAD_CHECKSUM_ADJUSTMENT = 8;

    private SfntNames() {}

    private record Table(String tag, byte[] data) {}

    private record NameRecord(int platform, int encoding, int language, int nameId, byte[] text) {}

    /**
     * {@code font} with every name ID 4 record set to {@code fullName}: UTF-16BE for the Unicode
     * and Windows platforms (0 and 3), ISO-8859-1 for the others.
     *
     * @throws IllegalArgumentException if {@code font} isn't a well-formed TrueType or OpenType
     *     file with a format 0 name table that has a full name record
     */
    static byte[] withFullName(byte[] font, String fullName) {
        List<Table> tables = tables(font);
        boolean renamed = false;
        for (int i = 0; i < tables.size(); i++) {
            if (tables.get(i).tag().equals("name")) {
                tables.set(i, new Table("name", renamed(tables.get(i).data(), fullName)));
                renamed = true;
            }
        }
        if (!renamed) {
            throw new IllegalArgumentException("the font has no name table");
        }
        return assemble(Arrays.copyOfRange(font, 0, 4), tables);
    }

    private static List<Table> tables(byte[] font) {
        if (font.length < TABLE_DIRECTORY) {
            throw new IllegalArgumentException("a font file is " + font.length + " bytes");
        }
        int count = u16(font, 4);
        if (TABLE_DIRECTORY + count * TABLE_RECORD > font.length) {
            throw new IllegalArgumentException("the table directory runs past the end of the file");
        }
        List<Table> tables = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int record = TABLE_DIRECTORY + i * TABLE_RECORD;
            String tag = new String(font, record, 4, StandardCharsets.ISO_8859_1);
            long offset = u32(font, record + 8);
            long length = u32(font, record + 12);
            if (offset + length > font.length) {
                throw new IllegalArgumentException("table '" + tag + "' runs past the end of the file");
            }
            tables.add(new Table(tag, Arrays.copyOfRange(font, (int) offset, (int) (offset + length))));
        }
        return tables;
    }

    private static byte[] renamed(byte[] name, String fullName) {
        if (name.length < 6 || u16(name, 0) != 0) {
            throw new IllegalArgumentException("only a format 0 name table can be rewritten");
        }
        int count = u16(name, 2);
        int storage = u16(name, 4);
        if (6 + count * NAME_RECORD > name.length || storage > name.length) {
            throw new IllegalArgumentException("the name table's records run past its end");
        }
        List<NameRecord> records = new ArrayList<>(count);
        boolean hasFullName = false;
        for (int i = 0; i < count; i++) {
            int at = 6 + i * NAME_RECORD;
            int platform = u16(name, at);
            int nameId = u16(name, at + 6);
            int length = u16(name, at + 8);
            int offset = storage + u16(name, at + 10);
            if (offset + length > name.length) {
                throw new IllegalArgumentException("name record " + i + " runs past the table");
            }
            byte[] text = Arrays.copyOfRange(name, offset, offset + length);
            if (nameId == FULL_FONT_NAME) {
                text = fullName.getBytes(charset(platform));
                hasFullName = true;
            }
            records.add(new NameRecord(platform, u16(name, at + 2), u16(name, at + 4), nameId, text));
        }
        if (!hasFullName) {
            throw new IllegalArgumentException("the name table has no full font name (ID 4)");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU16(out, 0);
        writeU16(out, count);
        writeU16(out, 6 + count * NAME_RECORD);
        int offset = 0;
        for (NameRecord record : records) {
            writeU16(out, record.platform());
            writeU16(out, record.encoding());
            writeU16(out, record.language());
            writeU16(out, record.nameId());
            writeU16(out, record.text().length);
            writeU16(out, offset);
            offset += record.text().length;
        }
        if (offset > 0xFFFF) {
            throw new IllegalArgumentException("the name table's strings exceed 64 KB");
        }
        records.forEach(record -> out.writeBytes(record.text()));
        return out.toByteArray();
    }

    private static Charset charset(int platform) {
        return platform == 0 || platform == 3 ? StandardCharsets.UTF_16BE
                : StandardCharsets.ISO_8859_1;
    }

    private static byte[] assemble(byte[] version, List<Table> tables) {
        int count = tables.size();
        int[] offsets = new int[count];
        int at = TABLE_DIRECTORY + count * TABLE_RECORD;
        for (int i = 0; i < count; i++) {
            offsets[i] = at;
            at += padded(tables.get(i).data().length);
        }
        byte[] font = new byte[at];
        System.arraycopy(version, 0, font, 0, 4);
        putU16(font, 4, count);
        int power = Integer.highestOneBit(Math.max(count, 1));
        putU16(font, 6, power * 16);                                    // searchRange
        putU16(font, 8, Integer.numberOfTrailingZeros(power));          // entrySelector
        putU16(font, 10, count * 16 - power * 16);                      // rangeShift
        int headAt = -1;
        for (int i = 0; i < count; i++) {
            Table table = tables.get(i);
            byte[] data = table.data();
            if (table.tag().equals("head")) {
                if (data.length < HEAD_CHECKSUM_ADJUSTMENT + 4) {
                    throw new IllegalArgumentException("the head table is too short");
                }
                data = data.clone();
                putU32(data, HEAD_CHECKSUM_ADJUSTMENT, 0);
                headAt = offsets[i];
            }
            System.arraycopy(data, 0, font, offsets[i], data.length);
            int record = TABLE_DIRECTORY + i * TABLE_RECORD;
            System.arraycopy(table.tag().getBytes(StandardCharsets.ISO_8859_1), 0, font, record, 4);
            putU32(font, record + 4, checksum(font, offsets[i], data.length));
            putU32(font, record + 8, offsets[i]);
            putU32(font, record + 12, data.length);
        }
        if (headAt >= 0) {
            long adjustment = (CHECKSUM_MAGIC - checksum(font, 0, font.length)) & 0xFFFFFFFFL;
            putU32(font, headAt + HEAD_CHECKSUM_ADJUSTMENT, adjustment);
        }
        return font;
    }

    /** The sum of the big-endian 32-bit words from {@code from}, zero-padded to a whole word. */
    static long checksum(byte[] data, int from, int length) {
        long sum = 0;
        for (int i = 0; i < padded(length); i += 4) {
            long word = 0;
            for (int b = 0; b < 4; b++) {
                word = (word << 8) | (i + b < length ? data[from + i + b] & 0xFF : 0);
            }
            sum = (sum + word) & 0xFFFFFFFFL;
        }
        return sum;
    }

    private static int padded(int length) {
        return (length + 3) & ~3;
    }

    private static int u16(byte[] data, int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }

    private static long u32(byte[] data, int at) {
        return ((long) u16(data, at) << 16) | u16(data, at + 2);
    }

    private static void writeU16(ByteArrayOutputStream out, int value) {
        out.write(value >> 8);
        out.write(value);
    }

    private static void putU16(byte[] data, int at, int value) {
        data[at] = (byte) (value >> 8);
        data[at + 1] = (byte) value;
    }

    private static void putU32(byte[] data, int at, long value) {
        putU16(data, at, (int) (value >> 16) & 0xFFFF);
        putU16(data, at + 2, (int) value & 0xFFFF);
    }
}
