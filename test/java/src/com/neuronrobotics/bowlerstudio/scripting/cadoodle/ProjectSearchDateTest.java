package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.Test;

public class ProjectSearchDateTest {
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2024-03-31T01:30:00Z"), ZoneOffset.UTC);

	@Test
	public void parsesStrictIsoAndUsDates() {
		assertDate("2024-02-29", "2024-02-29");
		assertDate("2/29/2024", "2024-02-29");
		assertDate("03/04/2024", "2024-03-04");
		assertDate("12/31/2023", "2023-12-31");
		assertDate("0001-01-01", "0001-01-01");
		assertDate("9999-12-31", "9999-12-31");
	}

	@Test
	public void incompleteDatesHaveDocumentedDefaults() {
		assertDate("2022", "2022-01-01");
		assertDate("2024-02", "2024-02-01");
		assertDate("March", "2024-03-01");
		assertDate("Feb 2020", "2020-02-01");
		assertDate("February 29", "2024-02-29");
		assertDate("29 February", "2024-02-29");
		assertDate("December", "2024-12-01");
	}

	@Test
	public void acceptsAllEnglishMonthsAndAbbreviations() {
		String[] names = {"January", "February", "March", "April", "May", "June", "July", "August", "September",
				"October", "November", "December"};
		for (int i = 0; i < names.length; i++) {
			Optional<LocalDate> expected = Optional.of(LocalDate.of(2024, i + 1, 1));
			assertEquals(names[i], expected, ProjectSearchDate.parse(names[i], CLOCK));
			assertEquals(names[i], expected, ProjectSearchDate.parse(names[i].substring(0, 3), CLOCK));
		}
		assertDate("Sept", "2024-09-01");
		assertDate("March 5, 2023", "2023-03-05");
		assertDate("Mar 5 2023", "2023-03-05");
		assertDate("5 March 2023", "2023-03-05");
	}

	@Test
	public void ignoresCaseAndWhitespaceIncludingUnicodeSpaces() {
		assertDate(" \t MARCH \n 5,\t2023 \r\n", "2023-03-05");
		assertDate("\u00a0LAST\u2003WEEK\u00a0", "2024-03-24");
		assertDate(" 2/29/2024 ", "2024-02-29");
		assertDate("iN 2 YEARS", "2026-03-31");
	}

	@Test
	public void parsesRelativePhrases() {
		assertDate("today", "2024-03-31");
		assertDate("now", "2024-03-31");
		assertDate("yesterday", "2024-03-30");
		assertDate("tomorrow", "2024-04-01");
		assertDate("day before yesterday", "2024-03-29");
		assertDate("day after tomorrow", "2024-04-02");
		assertDate("last day", "2024-03-30");
		assertDate("next day", "2024-04-01");
		assertDate("last week", "2024-03-24");
		assertDate("next week", "2024-04-07");
		assertDate("last month", "2024-02-29");
		assertDate("next month", "2024-04-30");
		assertDate("last year", "2023-03-31");
		assertDate("next year", "2025-03-31");
		for (String unit : new String[]{"day", "week", "month", "year"}) {
			assertDate("this " + unit, "2024-03-31");
			assertDate("0 " + unit + "s ago", "2024-03-31");
		}
		assertDate("1 day ago", "2024-03-30");
		assertDate("2 weeks ago", "2024-03-17");
		assertDate("3 months ago", "2023-12-31");
		assertDate("4 years ago", "2020-03-31");
		assertDate("in 1 day", "2024-04-01");
		assertDate("in 2 weeks", "2024-04-14");
		assertDate("in 3 months", "2024-06-30");
		assertDate("in 4 years", "2028-03-31");
	}

	@Test
	public void usesClockZoneAndCalendarArithmeticAcrossDstAndLeapYears() {
		Clock pacific = CLOCK.withZone(ZoneId.of("America/Los_Angeles"));
		assertEquals(Optional.of(LocalDate.of(2024, 3, 30)), ProjectSearchDate.parse("today", pacific));
		Clock newYear = Clock.fixed(Instant.parse("2024-01-01T01:00:00Z"), ZoneId.of("America/Los_Angeles"));
		assertEquals(Optional.of(LocalDate.of(2023, 2, 1)), ProjectSearchDate.parse("February", newYear));
		Clock leapDay = Clock.fixed(Instant.parse("2024-02-29T12:00:00Z"), ZoneOffset.UTC);
		assertEquals(Optional.of(LocalDate.of(2023, 2, 28)), ProjectSearchDate.parse("last year", leapDay));
		Clock dst = Clock.fixed(Instant.parse("2024-03-11T07:30:00Z"), ZoneId.of("America/Los_Angeles"));
		assertEquals(Optional.of(LocalDate.of(2024, 3, 10)), ProjectSearchDate.parse("yesterday", dst));
	}

	@Test
	public void rejectsInvalidDatesWithoutNormalizingThem() {
		for (String text : new String[]{"2023-02-29", "1900-02-29", "2/30/2024", "4/31/2024", "13/1/2024", "0/1/2024",
				"1/0/2024", "2024-00-01", "2024-13", "2024-01-00", "0000", "0000-01-01", "January 0000",
				"February 29 2023", "31 April", "April 31, 2024", "32 Jan 2024"}) {
			assertFalse(text, ProjectSearchDate.parse(text, CLOCK).isPresent());
		}
		assertDate("2000-02-29", "2000-02-29");
	}

	@Test
	public void rejectsUnsupportedInputRatherThanExtractingDatesFromProjectNames() {
		for (String text : new String[]{null, "", " \t\n", "\u00a0", "robot", "robot 2024", "March gearbox", "marching",
				"2024-01-01 extra", "2024-01-01T00:00:00Z", "2024-1-1", "1/2/24", "1/2", "2024/01/02", "31/12/2024",
				"Jan 1,", "Jan, 2024", "last weeks", "two days ago", "in -1 days", "1.5 days ago",
				"999999999999999999999 days ago", "in 9223372036854775807 weeks", "9223372036854775807 years ago",
				"2023-2024", "2024-01-01 to 2024-02-01"}) {
			assertFalse(String.valueOf(text), ProjectSearchDate.parse(text, CLOCK).isPresent());
		}
	}

	@Test(expected = NullPointerException.class)
	public void requiresAnExplicitClock() {
		ProjectSearchDate.parse("today", null);
	}

	@Test
	public void representativeInputsParseLocallyWithinTwoHundredMillisecondsEach() {
		String[] inputs = {"last week", "March 5, 2024", "2023", "2/29/2024", "2024-03-31", "in 2 months", "not a date",
				"February 30", "999999999999999999999 days ago"};
		long slowest = 0;
		for (int repetition = 0; repetition < 100; repetition++) {
			for (String input : inputs) {
				long start = System.nanoTime();
				ProjectSearchDate.parse(input, CLOCK);
				slowest = Math.max(slowest, System.nanoTime() - start);
			}
		}
		assertTrue("Slowest parse took " + slowest + "ns", slowest < 200000000L);
	}

	private static void assertDate(String input, String expected) {
		assertEquals(input, Optional.of(LocalDate.parse(expected)), ProjectSearchDate.parse(input, CLOCK));
	}
}
