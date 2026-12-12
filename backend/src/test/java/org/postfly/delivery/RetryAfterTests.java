package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RetryAfterTests {

    /** A Friday. */
    private static final Instant NOW = Instant.parse("2026-03-06T12:00:00Z");

    @ParameterizedTest
    @CsvSource({"0, 0", "1, 1", "30, 30", "120, 120", "86400, 86400", "007, 7", "000, 0"})
    void readsANumberOfSeconds(String value, long seconds) {
        assertThat(RetryAfter.parse(value, NOW)).contains(Duration.ofSeconds(seconds));
    }

    @ParameterizedTest
    @ValueSource(strings = {" 30", "30 ", "\t30\t", "  30  "})
    void ignoresSpaceAroundTheValue(String value) {
        assertThat(RetryAfter.parse(value, NOW)).contains(Duration.ofSeconds(30));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "999999999",
                "1000000000",
                "9223372036854775807",
                "9223372036854775808",
                "99999999999999999999999999999999999999999999",
                "000000000000000000000000001000000000"
            })
    void veryLargeNumberIsAVeryLongWaitAndNotAnError(String value) {
        assertThat(RetryAfter.parse(value, NOW)).contains(Duration.ofSeconds(999_999_999));
    }

    @Test
    void leadingZerosDoNotMakeANumberLarge() {
        assertThat(RetryAfter.parse("0000000000000000000000000000045", NOW))
                .contains(Duration.ofSeconds(45));
    }

    @Test
    void readsADateAsTheTimeUntilThen() {
        assertThat(RetryAfter.parse("Fri, 06 Mar 2026 12:00:25 GMT", NOW))
                .contains(Duration.ofSeconds(25));
        assertThat(RetryAfter.parse("Sat, 07 Mar 2026 13:30:00 GMT", NOW))
                .contains(Duration.ofHours(25).plusMinutes(30));
    }

    @Test
    void countsFromTheGivenTimeToTheMillisecond() {
        Instant now = Instant.parse("2026-03-06T12:00:00.250Z");

        assertThat(RetryAfter.parse("Fri, 06 Mar 2026 12:00:01 GMT", now))
                .contains(Duration.ofMillis(750));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Fri, 06 Mar 2026 12:00:00 GMT",
                "Fri, 06 Mar 2026 11:59:59 GMT",
                "Thu, 05 Mar 2026 12:00:30 GMT",
                "Sun, 06 Nov 1994 08:49:37 GMT",
                "Sunday, 06-Nov-94 08:49:37 GMT",
                "Sun Nov  6 08:49:37 1994"
            })
    void dateThatHasPassedIsNoWait(String value) {
        assertThat(RetryAfter.parse(value, NOW)).contains(Duration.ZERO);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Fri, 06 Mar 2026 12:01:00 GMT | 60",
                "Friday, 06-Mar-26 12:01:00 GMT | 60",
                "Fri Mar  6 12:01:00 2026 | 60",
                "Mon, 16 Mar 2026 12:00:00 GMT | 864000",
                "Monday, 16-Mar-26 12:00:00 GMT | 864000",
                "Mon Mar 16 12:00:00 2026 | 864000"
            })
    void readsAllThreeFormsOfAnHttpDate(String value, long seconds) {
        assertThat(RetryAfter.parse(value, NOW)).contains(Duration.ofSeconds(seconds));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    Thu, 01 Jan 2026 00:00:00 GMT | 2026-01-01T00:00:00Z
                    Thursday, 01-Jan-26 00:00:00 GMT | 2026-01-01T00:00:00Z
                    Thu Jan  1 00:00:00 2026 | 2026-01-01T00:00:00Z
                    Sun, 01 Feb 2026 00:00:00 GMT | 2026-02-01T00:00:00Z
                    Sunday, 01-Feb-26 00:00:00 GMT | 2026-02-01T00:00:00Z
                    Sun Feb  1 00:00:00 2026 | 2026-02-01T00:00:00Z
                    Tue, 03 Mar 2026 00:00:00 GMT | 2026-03-03T00:00:00Z
                    Tuesday, 03-Mar-26 00:00:00 GMT | 2026-03-03T00:00:00Z
                    Tue Mar  3 00:00:00 2026 | 2026-03-03T00:00:00Z
                    Wed, 01 Apr 2026 00:00:00 GMT | 2026-04-01T00:00:00Z
                    Wednesday, 01-Apr-26 00:00:00 GMT | 2026-04-01T00:00:00Z
                    Wed Apr  1 00:00:00 2026 | 2026-04-01T00:00:00Z
                    Fri, 01 May 2026 00:00:00 GMT | 2026-05-01T00:00:00Z
                    Friday, 01-May-26 00:00:00 GMT | 2026-05-01T00:00:00Z
                    Fri May  1 00:00:00 2026 | 2026-05-01T00:00:00Z
                    Mon, 01 Jun 2026 00:00:00 GMT | 2026-06-01T00:00:00Z
                    Monday, 01-Jun-26 00:00:00 GMT | 2026-06-01T00:00:00Z
                    Mon Jun  1 00:00:00 2026 | 2026-06-01T00:00:00Z
                    Sat, 04 Jul 2026 00:00:00 GMT | 2026-07-04T00:00:00Z
                    Saturday, 04-Jul-26 00:00:00 GMT | 2026-07-04T00:00:00Z
                    Sat Jul  4 00:00:00 2026 | 2026-07-04T00:00:00Z
                    Sat, 01 Aug 2026 00:00:00 GMT | 2026-08-01T00:00:00Z
                    Saturday, 01-Aug-26 00:00:00 GMT | 2026-08-01T00:00:00Z
                    Sat Aug  1 00:00:00 2026 | 2026-08-01T00:00:00Z
                    Tue, 01 Sep 2026 00:00:00 GMT | 2026-09-01T00:00:00Z
                    Tuesday, 01-Sep-26 00:00:00 GMT | 2026-09-01T00:00:00Z
                    Tue Sep  1 00:00:00 2026 | 2026-09-01T00:00:00Z
                    Thu, 01 Oct 2026 00:00:00 GMT | 2026-10-01T00:00:00Z
                    Thursday, 01-Oct-26 00:00:00 GMT | 2026-10-01T00:00:00Z
                    Thu Oct  1 00:00:00 2026 | 2026-10-01T00:00:00Z
                    Sun, 01 Nov 2026 00:00:00 GMT | 2026-11-01T00:00:00Z
                    Sunday, 01-Nov-26 00:00:00 GMT | 2026-11-01T00:00:00Z
                    Sun Nov  1 00:00:00 2026 | 2026-11-01T00:00:00Z
                    Tue, 01 Dec 2026 00:00:00 GMT | 2026-12-01T00:00:00Z
                    Tuesday, 01-Dec-26 00:00:00 GMT | 2026-12-01T00:00:00Z
                    Tue Dec  1 00:00:00 2026 | 2026-12-01T00:00:00Z
                    """)
    void readsEveryMonthAndDayNameInEveryForm(String value, Instant date) {
        Instant longBefore = Instant.parse("2025-12-31T00:00:00Z");

        assertThat(RetryAfter.parse(value, longBefore))
                .contains(Duration.between(longBefore, date));
    }

    @Test
    void namesInADateCanBeInAnyCase() {
        assertThat(RetryAfter.parse("FRIDAY, 06-MAR-26 12:01:00 GMT", NOW))
                .contains(Duration.ofSeconds(60));
        assertThat(RetryAfter.parse("fri mar  6 12:01:00 2026", NOW))
                .contains(Duration.ofSeconds(60));
    }

    @Test
    void yearOfTwoDigitsIsAtMostFiftyYearsAhead() {
        // 2076 is 50 years after 2026, 2077 would be 51: that one is read as 1977.
        assertThat(RetryAfter.parse("Friday, 06-Mar-76 12:00:00 GMT", NOW))
                .contains(Duration.between(NOW, Instant.parse("2076-03-06T12:00:00Z")));
        assertThat(RetryAfter.parse("Sunday, 06-Mar-77 12:00:00 GMT", NOW))
                .as("1977, which has passed")
                .contains(Duration.ZERO);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                " ",
                "soon",
                "-5",
                "+5",
                "1.5",
                "1e3",
                "0x10",
                "30s",
                "30 seconds",
                "30, 60",
                "٣٠",
                "2026-03-06T12:01:00Z",
                "06 Mar 2026",
                "Fri, 06 Mar 2026",
                "Fri, 31 Feb 2026 12:00:00 GMT",
                "Fri, 06 Mar 2026 25:00:00 GMT",
                "Mon, 06 Mar 2026 12:01:00 GMT",
                "Friday, 06-Mar-2026 12:01:00 GMT",
                "Fri Mar 6 12:01:00 2026 GMT",
                "Fri, 06 Mar 2026 12:01:00 GMT, 30"
            })
    void anythingElseIsNoAnswer(String value) {
        assertThat(RetryAfter.parse(value, NOW)).isEmpty();
    }
}
