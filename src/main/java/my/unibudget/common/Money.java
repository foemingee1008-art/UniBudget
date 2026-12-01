package my.unibudget.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An amount of Malaysian Ringgit stored as integer sen. All money in UniBudget flows through this type;
 * floating point is never used. Negative values are valid (e.g. a negative flexible balance).
 */
public record Money(long sen) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    /** Accepted user input: optional "RM", up to 7 ringgit digits, up to 2 decimal places. No sign. */
    public static final String INPUT_PATTERN = "^\\s*(?:[Rr][Mm])?\\s*\\d{1,7}(?:\\.\\d{1,2})?\\s*$";
    private static final Pattern INPUT = Pattern.compile(INPUT_PATTERN);

    public static Money ofSen(long sen) {
        return new Money(sen);
    }

    public static Money ofRinggit(long ringgit) {
        return new Money(Math.multiplyExact(ringgit, 100L));
    }

    /**
     * Parses user-entered ringgit such as "12.50", "RM 8" or "rm20.5" into sen.
     *
     * @throws IllegalArgumentException if the text is not a non-negative amount with at most two decimals
     */
    public static Money parse(String text) {
        if (text == null || !INPUT.matcher(text).matches()) {
            throw new IllegalArgumentException("Enter an amount like 12.50");
        }
        String digits = text.strip().replaceFirst("^[Rr][Mm]", "").strip();
        BigDecimal ringgit = new BigDecimal(digits);
        return new Money(ringgit.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact());
    }

    public static boolean isValidInput(String text) {
        return text != null && INPUT.matcher(text).matches();
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(sen, other.sen));
    }

    public Money minus(Money other) {
        return new Money(Math.subtractExact(sen, other.sen));
    }

    public Money times(long factor) {
        return new Money(Math.multiplyExact(sen, factor));
    }

    public Money negate() {
        return new Money(Math.negateExact(sen));
    }

    public boolean isNegative() {
        return sen < 0;
    }

    public boolean isPositive() {
        return sen > 0;
    }

    public static Money max(Money a, Money b) {
        return a.sen >= b.sen ? a : b;
    }

    /** Display form, e.g. "RM1,234.50" or "-RM70.50". */
    public String format() {
        long abs = Math.abs(sen);
        String body = String.format("RM%,d.%02d", abs / 100, abs % 100);
        return sen < 0 ? "-" + body : body;
    }

    /** Plain form for pre-filling inputs, e.g. "12.50". Negative values keep their sign. */
    public String toInputString() {
        return BigDecimal.valueOf(sen).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(sen, Objects.requireNonNull(other).sen);
    }

    @Override
    public String toString() {
        return format();
    }
}
