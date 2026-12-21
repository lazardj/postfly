package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Where the parts of a period begin and end. No database is asked here. */
class PeriodTests {

    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final Instant NOW = Instant.parse("2026-03-01T12:34:56.789Z");

    // The periods

    @Test
    void lastDayIsTwentyFourHoursAnHourAPart() {
        List<Instant> bounds = Period.DAY.bounds(NOW, UTC);

        assertThat(bounds).hasSize(25);
        assertThat(bounds.getFirst()).isEqualTo("2026-02-28T13:00:00Z");
        assertThat(bounds.getLast()).isEqualTo("2026-03-01T13:00:00Z");
        assertThat(lengthsOf(bounds)).containsOnly(Duration.ofHours(1));
    }

    @Test
    void lastWeekIsSevenDaysSixHoursAPart() {
        List<Instant> bounds = Period.WEEK.bounds(NOW, UTC);

        assertThat(bounds).hasSize(29);
        assertThat(bounds.getFirst()).isEqualTo("2026-02-22T18:00:00Z");
        assertThat(bounds.getLast()).isEqualTo("2026-03-01T18:00:00Z");
        assertThat(lengthsOf(bounds)).containsOnly(Duration.ofHours(6));
    }

    @Test
    void lastMonthIsThirtyDaysADayAPart() {
        List<Instant> bounds = Period.MONTH.bounds(NOW, UTC);

        assertThat(bounds).hasSize(31);
        assertThat(bounds.getFirst()).isEqualTo("2026-01-31T00:00:00Z");
        assertThat(bounds.getLast()).isEqualTo("2026-03-02T00:00:00Z");
        assertThat(lengthsOf(bounds)).containsOnly(Duration.ofDays(1));
    }

    @ParameterizedTest
    @EnumSource(Period.class)
    void lastPartHasTheMomentInIt(Period period) {
        for (String zone : List.of("UTC", "Europe/Berlin", "Asia/Kolkata", "America/St_Johns")) {
            List<Instant> bounds = period.bounds(NOW, ZoneId.of(zone));

            assertThat(bounds.get(bounds.size() - 2)).as(zone).isBeforeOrEqualTo(NOW);
            assertThat(bounds.getLast()).as(zone).isAfter(NOW);
        }
    }

    @ParameterizedTest
    @EnumSource(Period.class)
    void momentAtWhichAPartBeginsIsInThatPart(Period period) {
        Instant start = period.bounds(NOW, UTC).getLast().minus(lengthOfTheLastPart(period));

        List<Instant> bounds = period.bounds(start, UTC);

        assertThat(bounds.get(bounds.size() - 2)).isEqualTo(start);
    }

    @Test
    void sixHourPartsBeginAtZeroSixTwelveAndEighteenOClock() {
        assertThat(Period.WEEK.bounds(Instant.parse("2026-03-01T05:59:59Z"), UTC).getLast())
                .isEqualTo("2026-03-01T06:00:00Z");
        assertThat(Period.WEEK.bounds(Instant.parse("2026-03-01T06:00:00Z"), UTC).getLast())
                .isEqualTo("2026-03-01T12:00:00Z");
        assertThat(Period.WEEK.bounds(Instant.parse("2026-03-01T23:00:00Z"), UTC).getLast())
                .isEqualTo("2026-03-02T00:00:00Z");
    }

    // The time zone

    @Test
    void partsBeginAtTheHoursAndDaysOfTheTimeZone() {
        // 13:34 in Berlin, an hour ahead of UTC in winter.
        assertThat(Period.DAY.bounds(NOW, BERLIN).getLast()).isEqualTo("2026-03-01T13:00:00Z");
        assertThat(Period.WEEK.bounds(NOW, BERLIN).getLast()).isEqualTo("2026-03-01T17:00:00Z");
        assertThat(Period.MONTH.bounds(NOW, BERLIN).getLast()).isEqualTo("2026-03-01T23:00:00Z");
    }

    @ParameterizedTest
    @CsvSource({
        // 18:04 in India, 5:30 ahead of UTC.
        "Asia/Kolkata, DAY, 2026-03-01T13:30:00Z",
        "Asia/Kolkata, WEEK, 2026-03-01T18:30:00Z",
        "Asia/Kolkata, MONTH, 2026-03-01T18:30:00Z",
        // 09:04 in Newfoundland, 3:30 behind UTC.
        "America/St_Johns, DAY, 2026-03-01T13:30:00Z",
        "America/St_Johns, WEEK, 2026-03-01T15:30:00Z",
        "America/St_Johns, MONTH, 2026-03-02T03:30:00Z"
    })
    void timeZoneThatIsHalfAnHourOffHasPartsThatBeginAtItsWholeHours(
            String zone, Period period, Instant end) {
        assertThat(period.bounds(NOW, ZoneId.of(zone)).getLast()).isEqualTo(end);
    }

    // The clock that is put forward or back

    /** In Berlin, the clock went from 2:00 to 3:00 on 29 March 2026. It is noon there. */
    @Test
    void hourThatTheClockSkipsIsNoPart() {
        List<Instant> bounds = Period.DAY.bounds(Instant.parse("2026-03-29T10:00:00Z"), BERLIN);

        assertThat(bounds).as("23 parts").hasSize(24);
        assertThat(bounds.getFirst()).as("13:00 the day before").isEqualTo("2026-03-28T12:00:00Z");
        assertThat(bounds.getLast()).as("13:00").isEqualTo("2026-03-29T11:00:00Z");
        assertThat(lengthsOf(bounds)).containsOnly(Duration.ofHours(1));
    }

    @Test
    void partWithTheHourThatTheClockSkipsIsAnHourShorter() {
        Instant noon = Instant.parse("2026-03-29T10:00:00Z");

        assertThat(lengthsOf(Period.WEEK.bounds(noon, BERLIN)))
                .containsOnlyOnce(Duration.ofHours(5))
                .hasSize(28)
                .filteredOn(length -> !length.equals(Duration.ofHours(5)))
                .containsOnly(Duration.ofHours(6));
        List<Duration> days = lengthsOf(Period.MONTH.bounds(noon, BERLIN));
        assertThat(days.getLast()).isEqualTo(Duration.ofHours(23));
        assertThat(days.subList(0, 29)).containsOnly(Duration.ofHours(24));
    }

    /** In Berlin, the clock went from 3:00 back to 2:00 on 25 October 2026. It is noon there. */
    @Test
    void hourThatTheClockHasTwiceIsOnePartOfTwoHours() {
        List<Instant> bounds = Period.DAY.bounds(Instant.parse("2026-10-25T11:00:00Z"), BERLIN);

        assertThat(bounds).as("24 parts").hasSize(25);
        assertThat(bounds.getFirst()).as("13:00 the day before").isEqualTo("2026-10-24T11:00:00Z");
        assertThat(bounds.getLast()).as("13:00").isEqualTo("2026-10-25T12:00:00Z");
        assertThat(bounds)
                .as("2:00 the first time")
                .contains(Instant.parse("2026-10-25T00:00:00Z"));
        assertThat(lengthsOf(bounds))
                .containsOnlyOnce(Duration.ofHours(2))
                .filteredOn(length -> !length.equals(Duration.ofHours(2)))
                .containsOnly(Duration.ofHours(1));
    }

    @Test
    void dayThatTheClockGoesBackOnIsTwentyFiveHours() {
        List<Duration> days =
                lengthsOf(Period.MONTH.bounds(Instant.parse("2026-10-25T11:00:00Z"), BERLIN));

        assertThat(days).hasSize(30);
        assertThat(days.getLast()).isEqualTo(Duration.ofHours(25));
    }

    // The names

    @Test
    void periodsAreNamedAsARequestNamesThem() {
        assertThat(Period.names()).containsExactly("24h", "7d", "30d");
        assertThat(Period.named("7d")).contains(Period.WEEK);
        assertThat(Period.named("7D")).isEmpty();
        assertThat(Period.named("WEEK")).isEmpty();
        assertThat(Period.named("")).isEmpty();
    }

    // Helpers

    private static List<Duration> lengthsOf(List<Instant> bounds) {
        List<Duration> lengths = new ArrayList<>();
        for (int i = 1; i < bounds.size(); i++) {
            lengths.add(Duration.between(bounds.get(i - 1), bounds.get(i)));
        }
        return lengths;
    }

    private static Duration lengthOfTheLastPart(Period period) {
        return lengthsOf(period.bounds(NOW, UTC)).getLast();
    }
}
