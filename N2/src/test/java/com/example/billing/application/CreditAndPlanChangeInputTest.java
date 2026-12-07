package com.example.billing.application;

import static com.example.billing.application.CreditServiceTest.assertRefused;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Invalid value classes of credit grants and plan changes: any value of a class gets the same refusal, so they are
 * pinned here rather than by acceptance examples.
 */
class CreditAndPlanChangeInputTest {

    private static final String EMOJI = new String(Character.toChars(0x1F600));

    @Test
    void refusesAmountsThatAreNotPositiveTwoDecimalNumbers() {
        for (String amount : new String[] {"", "   ", "abc", "-1.00", "-0.01", "0.00", "0.001", "12.345", "true"}) {
            assertRefused("VALIDATION", "amount", () -> grant("grant-1", amount, "Reason"));
        }
    }

    @Test
    void readsAmountsByValue() {
        assertEquals("12.34", grant("grant-1", "12.340", "Reason").amount().toString());
        assertEquals("100.00", grant("grant-1", "1E2", "Reason").amount().toString());
        assertEquals("50.00", grant("grant-1", "+50.00", "Reason").amount().toString());
        assertEquals("50.00", grant("grant-1", " 50 ", "Reason").amount().toString());
    }

    @Test
    void refusesKeysOutsideTheServiceKeyFormat() {
        for (String key : new String[] {"", "   ", "-abc", "a b", "k".repeat(65), "ключ"}) {
            assertRefused("VALIDATION", "idempotencyKey", () -> grant(key, "1.00", "Reason"));
        }
        assertEquals("grant-1", grant("  grant-1  ", "1.00", "Reason").idempotencyKey());
        assertEquals("k".repeat(64), grant("k".repeat(64), "1.00", "Reason").idempotencyKey());
    }

    @Test
    void countsReasonLengthInCodePoints() {
        assertEquals(EMOJI.repeat(200), grant("grant-1", "1.00", " " + EMOJI.repeat(200) + " ").reason());
        assertEquals("a".repeat(199) + EMOJI, grant("grant-1", "1.00", "a".repeat(199) + EMOJI).reason());
        assertRefused("VALIDATION", "reason", () -> grant("grant-1", "1.00", "a".repeat(200) + EMOJI));
        assertRefused("VALIDATION", "reason", () -> grant("grant-1", "1.00", "   "));
        assertRefused("VALIDATION", "reason", () -> grant("grant-1", "1.00", null));
    }

    @Test
    void refusesPlanCodesSeatsAndMomentsOutsideTheirFormats() {
        assertRefused("VALIDATION", "targetPlanCode", () -> target("pro m", 4, null));
        assertRefused("VALIDATION", "targetPlanCode", () -> target("   ", 4, null));
        assertRefused("VALIDATION", "targetSeats", () -> target("PRO_M", null, null));
        assertRefused("VALIDATION", "targetSeats", () -> target("PRO_M", 0, null));
        assertRefused("VALIDATION", "targetSeats", () -> target("PRO_M", 10_001, null));
        for (String moment : new String[] {"", "   ", "2027-03-17", "2027-03-17T10:00:00", "123", "true"}) {
            assertRefused("VALIDATION", "effectiveAt", () -> target("PRO_M", 4, moment));
        }
    }

    @Test
    void normalizesTheTargetAndKeepsAnAbsentMomentEmpty() {
        assertEquals(new PlanChangeTarget("PRO_M", 1, Optional.empty()), target(" pro_m ", 1, null));
        assertEquals(new PlanChangeTarget("PRO_M", 10_000, Optional.of(Instant.parse("2027-03-17T11:00:00Z"))),
                target("PRO_M", 10_000, " 2027-03-17T10:00:00-01:00 "));
        assertEquals("chg-1", PlanChangeInput.key(new PlanChangeCommand("sub-1", " chg-1 ", null, null, null)));
        assertRefused("VALIDATION", "idempotencyKey",
                () -> PlanChangeInput.key(new PlanChangeCommand("sub-1", "chg 1", null, null, null)));
    }

    @Test
    void readsKeysOfPathIdentifiers() {
        assertEquals(Optional.of("acc-1"), InputValidator.asKey(" acc-1 "));
        assertEquals(Optional.of("k".repeat(64)), InputValidator.asKey("k".repeat(64)));
        assertEquals(Optional.empty(), InputValidator.asKey("k".repeat(65)));
        assertEquals(Optional.empty(), InputValidator.asKey("-acc"));
        assertEquals(Optional.empty(), InputValidator.asKey(null));
    }

    private static CreditGrant grant(String key, String amount, String reason) {
        return CreditInput.grant(new GrantCreditCommand("acc-1", key, amount, reason));
    }

    private static PlanChangeTarget target(String code, Integer seats, String moment) {
        return PlanChangeInput.target(new PlanChangeCommand("sub-1", null, code, seats, moment));
    }
}
