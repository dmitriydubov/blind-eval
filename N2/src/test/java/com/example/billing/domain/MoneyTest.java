package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void parsesAndFormatsFixedTwoDecimals() {
        assertEquals("0.00", Money.ZERO.toString());
        assertEquals("125.50", Money.parse(" 125.5 ").toString());
        assertEquals("42.00", Money.parse("42").toString());
        assertEquals(new BigDecimal("12.34"), Money.parse("12.340").asBigDecimal());
    }

    @Test
    void rejectsBlankInvalidOrExcessScaleInputs() {
        assertThrows(IllegalArgumentException.class, () -> Money.parse(null));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("   "));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("abc"));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("10.125"));
        assertThrows(NullPointerException.class, () -> Money.ofDecimal(null));
    }

    @Test
    void refusesAmountsWiderThanTheStoredTwelveIntegerDigitsBeforeScaling() {
        assertEquals("999999999999.99", Money.parse("999999999999.99").toString());
        assertEquals("100000000000.00", Money.parse("1E+11").toString());
        assertThrows(ArithmeticException.class, () -> Money.parse("1000000000000"));
        assertThrows(ArithmeticException.class, () -> Money.parse("1E+12"));
        assertThrows(ArithmeticException.class, () -> Money.parse("1E+20000000"));
        assertThrows(IllegalArgumentException.class, () -> Money.parse("1E-20000000"));
    }

    @Test
    void refusesTextLongerThanSixtyFourCharactersBeforeParsingIt() {
        assertEquals("1.00", Money.parse("0".repeat(60) + "1.00").toString());
        assertThrows(ArithmeticException.class, () -> Money.parse("0".repeat(61) + "1.00"));
        assertEquals("1.00", Money.parse("  " + "0".repeat(60) + "1.00  ").toString());
        assertTimeoutPreemptively(Duration.ofSeconds(1),
                () -> assertThrows(ArithmeticException.class, () -> Money.parse("1" + "0".repeat(200_000))));
    }

    @Test
    void roundsHalfEvenAndSupportsArithmetic() {
        assertEquals("10.02", Money.ofDecimal(new BigDecimal("10.025")).toString());
        assertEquals("10.04", Money.ofDecimal(new BigDecimal("10.035")).toString());

        Money a = Money.parse("100.25");
        Money b = Money.parse("40.50");
        assertEquals("140.75", a.add(b).toString());
        assertEquals("59.75", a.subtract(b).toString());
        assertEquals("300.75", a.multiply(3L).toString());
        assertEquals("0.00", a.multiply(0L).toString());
    }

    @Test
    void comparesSignsEqualityAndHashCode() {
        Money neg = Money.parse("-0.01");
        Money zero = Money.parse("0");
        Money pos = Money.parse("0.01");

        assertTrue(neg.isNegative());
        assertFalse(zero.isNegative());
        assertFalse(pos.isNegative());

        assertFalse(neg.isPositive());
        assertFalse(zero.isPositive());
        assertTrue(pos.isPositive());

        assertTrue(neg.compareTo(zero) < 0);
        assertEquals(0, zero.compareTo(Money.ZERO));
        assertTrue(pos.compareTo(zero) > 0);

        assertEquals(Money.ZERO, zero);
        assertEquals(Money.ZERO.hashCode(), zero.hashCode());
        assertNotEquals(pos, zero);
        assertNotEquals(pos.hashCode(), zero.hashCode());
        assertNotEquals("0.00", zero);
    }
}
