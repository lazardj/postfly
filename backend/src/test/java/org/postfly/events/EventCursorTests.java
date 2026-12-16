package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class EventCursorTests {

    private static final String ID = "0193a6b2-7c1e-7000-8000-00000000000a";
    private static final String TIME = "2026-03-01T12:00:00.123456Z";

    @ParameterizedTest
    @ValueSource(
            strings = {
                "2026-03-01T12:00:00Z",
                "2026-03-01T12:00:00.123456Z",
                "2026-03-01T12:00:00.000001Z",
                "2026-03-01T12:00:00.123456789Z",
                "1970-01-01T00:00:00Z",
                "0001-01-01T00:00:00Z",
                "9999-12-31T23:59:59.999999Z"
            })
    void cursorIsReadBackAsItWasWritten(String time) {
        EventCursor cursor = new EventCursor(Instant.parse(time), UUID.fromString(ID));

        assertThat(EventCursor.decode(cursor.encode())).contains(cursor);
    }

    @Test
    void cursorIsTextThatGoesIntoAUrlAsItIs() {
        for (int i = 0; i < 200; i++) {
            EventCursor cursor =
                    new EventCursor(Instant.parse(TIME).plusNanos(i * 1_000L), UUID.randomUUID());

            assertThat(cursor.encode()).matches("[A-Za-z0-9_-]+");
            assertThat(EventCursor.decode(cursor.encode())).contains(cursor);
        }
    }

    @Test
    void cursorsOfTwoPlacesDiffer() {
        EventCursor cursor = new EventCursor(Instant.parse(TIME), UUID.fromString(ID));

        assertThat(new EventCursor(Instant.parse(TIME).plusNanos(1_000), UUID.fromString(ID)))
                .extracting(EventCursor::encode)
                .isNotEqualTo(cursor.encode());
        assertThat(
                        new EventCursor(
                                Instant.parse(TIME),
                                UUID.fromString("0193a6b2-7c1e-7000-8000-00000000000b")))
                .extracting(EventCursor::encode)
                .isNotEqualTo(cursor.encode());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "abc", "!!!", "null", "0", "%%%", "a b", "===", ID, TIME})
    void textThatIsNoCursorIsNotReadAsOne(String text) {
        assertThat(EventCursor.decode(text)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                ",",
                "no separator",
                TIME,
                ID,
                TIME + ",",
                "," + ID,
                TIME + ID,
                TIME + ";" + ID,
                ID + "," + TIME,
                TIME + "," + ID + ",",
                TIME + "," + ID + " ",
                " " + TIME + "," + ID,
                TIME + ", " + ID,
                TIME + "," + ID + "," + ID,
                TIME + ",1-1-1-1-1",
                TIME + ",0193a6b27c1e700080000000000000a0",
                TIME + ",0193a6b2-7c1e-7000-8000-00000000000g",
                TIME + ",orders",
                "yesterday," + ID,
                "2026-03-01," + ID,
                "2026-03-01T12:00:00," + ID,
                "1772366400," + ID,
                "0000-12-31T23:59:59Z," + ID,
                "+10000-01-01T00:00:00Z," + ID,
                "-0001-01-01T00:00:00Z," + ID
            })
    void textThatHoldsSomethingElseThanATimeAndAnIdIsNotReadAsACursor(String held) {
        String text =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(held.getBytes(StandardCharsets.UTF_8));

        assertThat(EventCursor.decode(text)).isEmpty();
    }

    @Test
    void idOfACursorIsReadInCapitalsToo() {
        String text =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(
                                (TIME + "," + ID.toUpperCase()).getBytes(StandardCharsets.UTF_8));

        assertThat(EventCursor.decode(text))
                .contains(new EventCursor(Instant.parse(TIME), UUID.fromString(ID)));
    }

    @Test
    void bytesThatAreNoTextAreNotReadAsACursor() {
        String text =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(new byte[] {(byte) 0xff, (byte) 0xfe, 0x00, 0x2c, 0x01});

        assertThat(EventCursor.decode(text)).isEmpty();
    }
}
