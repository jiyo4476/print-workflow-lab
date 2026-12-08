package dev.yjimmy.printlab.afp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class OverlayWriterTest {

    @Test
    public void writesBalancedOverlayResource() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpWriter afp = new AfpWriter(out);
        OverlayWriter.writeResourceGroup(afp, OverlayWriter.NAME);
        afp.flush();

        StringBuilder dump = new StringBuilder();
        int problems;
        try (var in = new ByteArrayInputStream(out.toByteArray())) {
            problems = new AfpDump().dump(in, dump);
        }

        assertThat(problems).as(dump.toString()).isZero();
        List<FieldType> types = new ArrayList<>();
        try (AfpReader reader = new AfpReader(new ByteArrayInputStream(out.toByteArray()))) {
            reader.forEachRemaining(f -> types.add(f.type()));
        }
        assertThat(types).containsSubsequence(FieldType.BRG, FieldType.BRS, FieldType.BMO,
                FieldType.BAG, FieldType.MCF, FieldType.PGD, FieldType.PTD, FieldType.EAG,
                FieldType.PTX, FieldType.EMO, FieldType.ERS, FieldType.ERG);
    }

    @Test
    public void mapPageOverlayRoundTripsThroughReadMapPageOverlay() {
        byte[] data = OverlayWriter.mapPageOverlay(OverlayWriter.NAME, OverlayWriter.LOCAL_ID);

        assertThat(OverlayWriter.readMapPageOverlay(data))
                .containsExactly(new OverlayWriter.Mapping(OverlayWriter.NAME,
                        OverlayWriter.LOCAL_ID));
    }

    @Test
    public void readMapPageOverlayRejectsAnOverlayNameTripletTooShortForItsName() {
        byte[] data = {0x00, 0x06, 0x04, 0x02, (byte) 0x84, 0x00};

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> OverlayWriter.readMapPageOverlay(data));

        assertThat(e.getMessage()).contains("too short");
    }

    @Test
    public void readMapPageOverlayRejectsALocalIdTripletTooShortForItsId() {
        byte[] data = {0x00, 0x05, 0x03, 0x24, 0x02};

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> OverlayWriter.readMapPageOverlay(data));

        assertThat(e.getMessage()).contains("too short");
    }

    @Test
    public void includePageOverlayKeepsOriginsBeyondSixteenBits() {
        byte[] data = OverlayWriter.includePageOverlay(OverlayWriter.NAME, 40_000, -40_000);

        assertThat(OverlayWriter.readIncludePageOverlay(data))
                .isEqualTo(new OverlayWriter.Placement(OverlayWriter.NAME, 40_000, -40_000));
    }

    @Test
    public void includePageOverlayRoundTripsTheThreeByteLimits() {
        byte[] data = OverlayWriter.includePageOverlay(OverlayWriter.NAME, 8_388_607, -8_388_608);

        assertThat(OverlayWriter.readIncludePageOverlay(data))
                .isEqualTo(new OverlayWriter.Placement(OverlayWriter.NAME, 8_388_607, -8_388_608));
    }

    @Test
    public void includePageOverlayRejectsAnOriginPastTheThreeByteLimit() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> OverlayWriter.includePageOverlay(OverlayWriter.NAME, 8_388_608, 0));

        assertThat(e.getMessage()).contains("8388608").contains("8388607");
    }

    @Test
    public void includePageOverlayRoundTripsItsOrigin() {
        byte[] data = OverlayWriter.includePageOverlay(OverlayWriter.NAME, 1440, 48);

        assertThat(OverlayWriter.readIncludePageOverlay(data))
                .isEqualTo(new OverlayWriter.Placement(OverlayWriter.NAME, 1440, 48));
    }
}
