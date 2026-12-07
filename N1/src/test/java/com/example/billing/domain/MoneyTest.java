package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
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

    @Test
    void proratesWithSingleHalfEvenRoundingOfTheExactQuotient() {
        Money monthly = Money.parse("80.00");
        assertEquals("38.71", monthly.prorate(15L, 31L).toString());
        assertEquals("80.00", monthly.prorate(31L, 31L).toString());
        assertEquals("0.00", monthly.prorate(0L, 31L).toString());
        assertEquals("33.33", Money.parse("100.00").prorate(1L, 3L).toString());
        assertEquals("0.02", Money.parse("0.05").prorate(1L, 2L).toString());
        assertEquals("0.08", Money.parse("0.15").prorate(1L, 2L).toString());
        assertEquals("-0.02", Money.parse("-0.05").prorate(1L, 2L).toString());
        assertThrows(IllegalArgumentException.class, () -> monthly.prorate(1L, 0L));
        assertThrows(IllegalArgumentException.class, () -> monthly.prorate(1L, -31L));
    }

    @Test
    void negatesAndPicksTheSmallerAmount() {
        Money small = Money.parse("12.34");
        Money large = Money.parse("56.78");

        assertEquals("-12.34", small.negate().toString());
        assertEquals("12.34", small.negate().negate().toString());
        assertEquals("0.00", Money.ZERO.negate().toString());

        assertEquals(small, small.min(large));
        assertEquals(small, large.min(small));
        assertEquals(small, small.min(Money.parse("12.34")));
        assertEquals(Money.ZERO, Money.ZERO.min(small));
    }

    @Test
    void exposesLargestStorableAmount() {
        assertEquals("999999999999.99", Money.MAX_STORABLE.toString());
        assertTrue(Money.MAX_STORABLE.add(Money.parse("0.01")).compareTo(Money.MAX_STORABLE) > 0);
    }
}
