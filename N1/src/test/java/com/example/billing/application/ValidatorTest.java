package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.BillingCycle;
import com.example.billing.domain.Money;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ValidatorTest {

    @Test
    void validatesCodesKeysExternalRefsTextsAndEnums() {
        assertEquals("PRO_2027-A", InputValidator.requireCode(" pro_2027-a ", "code"));
        assertEquals("key_1:a.b-c", InputValidator.requireKey(" key_1:a.b-c ", "idempotencyKey"));
        assertEquals("org-42", InputValidator.requireExternalRef(" org-42 ", "externalRef"));
        assertEquals("Acme Corp", InputValidator.requireText(" Acme Corp ", "name"));
        assertEquals(BillingCycle.MONTHLY, InputValidator.requireEnum("monthly", BillingCycle.class, "cycle"));

        assertEquals("A".repeat(64), InputValidator.requireCode("a".repeat(64), "code"));
        assertInvalid(() -> InputValidator.requireCode("a".repeat(65), "code"), "code");
        assertInvalid(() -> InputValidator.requireCode(null, "code"), "code");
        assertInvalid(() -> InputValidator.requireCode("   ", "code"), "code");
        assertInvalid(() -> InputValidator.requireCode("-bad", "code"), "code");

        assertEquals("k".repeat(64), InputValidator.requireKey("k".repeat(64), "key"));
        assertInvalid(() -> InputValidator.requireKey("k".repeat(65), "key"), "key");
        assertInvalid(() -> InputValidator.requireKey("bad space", "key"), "key");

        assertEquals("r".repeat(128), InputValidator.requireExternalRef("r".repeat(128), "externalRef"));
        assertInvalid(() -> InputValidator.requireExternalRef("r".repeat(129), "externalRef"), "externalRef");

        assertEquals("t".repeat(200), InputValidator.requireText("t".repeat(200), "name"));
        assertInvalid(() -> InputValidator.requireText("t".repeat(201), "name"), "name");
        assertInvalid(() -> InputValidator.requireText(null, "name"), "name");
        assertInvalid(() -> InputValidator.requireText("   ", "name"), "name");

        BillingException enumErr = assertThrows(
                BillingException.class,
                () -> InputValidator.requireEnum("WEEKLY", BillingCycle.class, "cycle")
        );
        assertEquals("cycle", enumErr.detail());
        assertNotNull(enumErr.getCause());
    }

    @Test
    void validatesMoneySeatsLongsDatesAndInstants() {
        assertEquals(Money.ZERO, ScalarValidator.requireNonNegativeMoney("0", "overage"));
        assertEquals(Money.parse("1.50"), ScalarValidator.requireNonNegativeMoney("1.5", "overage"));
        assertInvalid(() -> ScalarValidator.requireNonNegativeMoney("-0.01", "overage"), "overage");
        assertInvalid(() -> ScalarValidator.requireNonNegativeMoney("bad", "overage"), "overage");

        assertEquals(Money.parse("0.01"), ScalarValidator.requirePositiveMoney("0.01", "basePrice"));
        assertInvalid(() -> ScalarValidator.requirePositiveMoney("0.00", "basePrice"), "basePrice");
        assertInvalid(() -> ScalarValidator.requirePositiveMoney("-1.00", "basePrice"), "basePrice");

        assertEquals(1, ScalarValidator.requireSeats(1, "seats"));
        assertEquals(10_000, ScalarValidator.requireSeats(10_000, "seats"));
        assertInvalid(() -> ScalarValidator.requireSeats(null, "seats"), "seats");
        assertInvalid(() -> ScalarValidator.requireSeats(0, "seats"), "seats");
        assertInvalid(() -> ScalarValidator.requireSeats(10_001, "seats"), "seats");

        assertEquals(0L, ScalarValidator.requireNonNegativeLong(0L, "includedUnits"));
        assertInvalid(() -> ScalarValidator.requireNonNegativeLong(null, "includedUnits"), "includedUnits");
        assertInvalid(() -> ScalarValidator.requireNonNegativeLong(-1L, "includedUnits"), "includedUnits");

        assertEquals(1L, ScalarValidator.requirePositiveLong(1L, "units"));
        assertInvalid(() -> ScalarValidator.requirePositiveLong(null, "units"), "units");
        assertInvalid(() -> ScalarValidator.requirePositiveLong(0L, "units"), "units");

        assertEquals(LocalDate.of(2027, 3, 1), ScalarValidator.requireDate("2027-03-01", "startDate"));
        assertInvalid(() -> ScalarValidator.requireDate("not-a-date", "startDate"), "startDate");

        assertEquals(Instant.parse("2027-03-01T10:00:00Z"), ScalarValidator.requireInstant("2027-03-01T10:00:00Z", "recordedAt"));
        assertInvalid(() -> ScalarValidator.requireInstant("not-an-instant", "recordedAt"), "recordedAt");

        assertEquals(null, ScalarValidator.optionalInstant(null, "effectiveAt"));
        assertEquals(Instant.parse("2027-03-17T10:00:00Z"), ScalarValidator.optionalInstant(" 2027-03-17T10:00:00Z ", "effectiveAt"));
        assertEquals(Instant.parse("2027-03-17T08:00:00Z"), ScalarValidator.optionalInstant("2027-03-17T10:00:00+02:00", "effectiveAt"));
        assertInvalid(() -> ScalarValidator.optionalInstant("", "effectiveAt"), "effectiveAt");
        assertInvalid(() -> ScalarValidator.optionalInstant("  ", "effectiveAt"), "effectiveAt");
        assertInvalid(() -> ScalarValidator.optionalInstant("2027-03-17", "effectiveAt"), "effectiveAt");
    }

    @Test
    void constructsAllBillingExceptionKinds() {
        BillingException nf = BillingException.notFound("sub-1");
        assertEquals(BillingException.Kind.NOT_FOUND, nf.kind());
        assertEquals("NOT_FOUND", nf.code());
        assertEquals("sub-1", nf.detail());

        RuntimeException root = new RuntimeException("dup");
        BillingException conflictWithCause = BillingException.conflict("DUP", "x", root);
        assertEquals(BillingException.Kind.CONFLICT, conflictWithCause.kind());
        assertEquals(root, conflictWithCause.getCause());

        BillingException unproc = BillingException.unprocessable("RULE", "y");
        assertEquals(BillingException.Kind.UNPROCESSABLE, unproc.kind());
        assertEquals("RULE", unproc.code());
        assertEquals("y", unproc.detail());
    }

    private static void assertInvalid(Runnable call, String expectedField) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(expectedField, ex.detail());
    }
}
