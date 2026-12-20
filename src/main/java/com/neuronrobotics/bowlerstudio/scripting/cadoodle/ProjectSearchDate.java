package com.neuronrobotics.bowlerstudio.scripting.cadoodle;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local, deterministic English date input for project search; no network or I/O.
 * <p>
 * Accepts yyyy-MM-dd, US M/d/yyyy, four-digit years, English month names (full
 * or three-letter abbreviations, also Sept), month/year, month/day[/year] in
 * words (e.g. March 5, 2024 or 5 Mar 2024), and yyyy-MM. A year alone means
 * January 1; a month without a day means its first day. Missing years use the
 * clock's current year, not the nearest occurrence.
 * <p>
 * Relative forms: today, now, yesterday, tomorrow, day before yesterday, day
 * after tomorrow; last/this/next day/week/month/year; N days/weeks/months/years
 * ago; in N days/weeks/months/years. Last/next week means seven days before/after
 * today, not a calendar-week boundary; this always means today. Month/year
 * arithmetic uses LocalDate's end-of-month clamping.
 * <p>
 * Input is case-insensitive and whitespace-tolerant. The whole input must match;
 * invalid dates, unknown text, two-digit years, times and ranges return empty.
 * Explicit years must be 0001 through 9999. Relative dates use the supplied
 * clock's zone. Instances are unnecessary; parsing is thread-safe.
 */
public final class ProjectSearchDate {
	private static final Pattern SPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern ISO = Pattern.compile("([0-9]{4})-([0-9]{2})(?:-([0-9]{2}))?");
	private static final Pattern US = Pattern.compile("([0-9]{1,2})/([0-9]{1,2})/([0-9]{4})");
	private static final Pattern YEAR = Pattern.compile("[0-9]{4}");
	private static final Pattern MONTH_FIRST = Pattern
			.compile("([a-z]+)(?: ([0-9]{4})| ([0-9]{1,2})(?:,? ([0-9]{4}))?)?");
	private static final Pattern DAY_FIRST = Pattern.compile("([0-9]{1,2}) ([a-z]+)(?: ([0-9]{4}))?");
	private static final Pattern RELATIVE = Pattern.compile("(last|this|next) (day|week|month|year)");
	private static final Pattern AGO = Pattern.compile("([0-9]+) (day|week|month|year)s? ago");
	private static final Pattern AHEAD = Pattern.compile("in ([0-9]+) (day|week|month|year)s?");

	private ProjectSearchDate() {
	}

	/**
	 * @param text date-like input; null and blank inputs return empty
	 * @param clock required clock for relative dates and omitted years
	 * @return the interpreted date, or empty for unsupported/invalid input
	 */
	public static Optional<LocalDate> parse(String text, Clock clock) {
		Objects.requireNonNull(clock, "clock");
		if (text == null) {
			return Optional.empty();
		}
		String value = SPACE.matcher(text).replaceAll(" ").trim().toLowerCase(Locale.ENGLISH);
		try {
			Matcher match = ISO.matcher(value);
			if (match.matches()) {
				return date(number(match.group(1)), number(match.group(2)),
						match.group(3) == null ? 1 : number(match.group(3)));
			}
			match = US.matcher(value);
			if (match.matches()) {
				return date(number(match.group(3)), number(match.group(1)), number(match.group(2)));
			}
			if (YEAR.matcher(value).matches()) {
				return date(number(value), 1, 1);
			}
			LocalDate today = LocalDate.now(clock);
			switch (value) {
				case "today" :
				case "now" :
					return Optional.of(today);
				case "yesterday" :
					return Optional.of(today.minusDays(1));
				case "tomorrow" :
					return Optional.of(today.plusDays(1));
				case "day before yesterday" :
					return Optional.of(today.minusDays(2));
				case "day after tomorrow" :
					return Optional.of(today.plusDays(2));
				default :
					break;
			}
			match = RELATIVE.matcher(value);
			if (match.matches()) {
				long amount = "last".equals(match.group(1)) ? -1 : "next".equals(match.group(1)) ? 1 : 0;
				return Optional.of(shift(today, amount, match.group(2)));
			}
			match = AGO.matcher(value);
			if (match.matches()) {
				return Optional.of(shift(today, -Long.parseLong(match.group(1)), match.group(2)));
			}
			match = AHEAD.matcher(value);
			if (match.matches()) {
				return Optional.of(shift(today, Long.parseLong(match.group(1)), match.group(2)));
			}
			match = MONTH_FIRST.matcher(value);
			if (match.matches()) {
				String year = match.group(2) == null ? match.group(4) : match.group(2);
				return date(year == null ? today.getYear() : number(year), month(match.group(1)),
						match.group(3) == null ? 1 : number(match.group(3)));
			}
			match = DAY_FIRST.matcher(value);
			if (match.matches()) {
				return date(match.group(3) == null ? today.getYear() : number(match.group(3)), month(match.group(2)),
						number(match.group(1)));
			}
		} catch (DateTimeException | ArithmeticException | NumberFormatException invalid) {
			return Optional.empty();
		}
		return Optional.empty();
	}

	private static int number(String value) {
		return Integer.parseInt(value);
	}

	private static Optional<LocalDate> date(int year, int month, int day) {
		return year < 1 || year > 9999 ? Optional.empty() : Optional.of(LocalDate.of(year, month, day));
	}

	private static int month(String value) {
		if ("sept".equals(value)) {
			return 9;
		}
		for (Month month : Month.values()) {
			if (month.name().equalsIgnoreCase(value)
					|| month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).equalsIgnoreCase(value)) {
				return month.getValue();
			}
		}
		return 0;
	}

	private static LocalDate shift(LocalDate date, long amount, String unit) {
		switch (unit) {
			case "day" :
				return date.plusDays(amount);
			case "week" :
				return date.plusWeeks(amount);
			case "month" :
				return date.plusMonths(amount);
			case "year" :
				return date.plusYears(amount);
			default :
				throw new IllegalArgumentException("Unsupported unit: " + unit);
		}
	}
}
