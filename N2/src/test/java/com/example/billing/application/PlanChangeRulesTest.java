package com.example.billing.application;

import static com.example.billing.application.CreditServiceTest.assertRefused;
import static com.example.billing.application.PlanChangeTestBed.MOMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.PlanChange;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanChangeRulesTest {

    private final PlanChangeTestBed bed = new PlanChangeTestBed();

    @Test
    void validatesFieldsBeforeLookingUpTheSubscription() {
        PlanChangeService service = bed.fx.planChangeService;
        assertRefused("VALIDATION", "idempotencyKey",
                () -> service.apply(new PlanChangeCommand("sub-missing", null, null, null, "")));
        assertRefused("VALIDATION", "targetPlanCode",
                () -> service.apply(new PlanChangeCommand("sub-missing", "chg-1", null, null, "")));
        assertRefused("VALIDATION", "targetSeats",
                () -> service.quote(new PlanChangeCommand("sub-missing", null, "PRO_M", 0, "")));
        assertRefused("VALIDATION", "targetSeats",
                () -> service.quote(new PlanChangeCommand("sub-missing", null, "PRO_M", 10_001, "")));
        assertRefused("VALIDATION", "effectiveAt",
                () -> service.quote(new PlanChangeCommand("sub-missing", null, "PRO_M", 10_000, "")));
        assertRefused("VALIDATION", "effectiveAt",
                () -> service.quote(new PlanChangeCommand("sub-missing", null, "PRO_M", 4, "2027-03-17")));
        assertRefused("NOT_FOUND", "sub-missing",
                () -> service.apply(new PlanChangeCommand("sub-missing", "chg-1", "PRO_M", 4, MOMENT)));
        assertRefused("NOT_FOUND", "-sub", () -> service.quote(new PlanChangeCommand("-sub", null, "PRO_M", 4, MOMENT)));
    }

    @Test
    void refusesInTheStrictOrderOfChecks() {
        bed.fx.usageService.record(new RecordUsageCommand(bed.subscription.id(), "usage-1", "API", 1001L,
                "2027-03-05T12:00:00Z"));
        bed.fx.subscriptionService.pause(bed.subscription.id());
        bed.fx.accountService.suspend(bed.account.id());

        assertRefused("NOT_FOUND", "MISSING_M", () -> bed.apply("chg-1", "missing_m", 4, MOMENT));
        assertRefused("SUBSCRIPTION_NOT_ACTIVE", "PAUSED", () -> bed.apply("chg-1", "OLD_M", 4, MOMENT));
        bed.fx.subscriptionService.resume(bed.subscription.id());
        assertRefused("ACCOUNT_SUSPENDED", bed.account.id(), () -> bed.apply("chg-1", "OLD_M", 4, MOMENT));
        bed.fx.accountService.activate(bed.account.id());
        assertRefused("PLAN_INACTIVE", "OLD_Y", () -> bed.quote("old_y", 4, MOMENT));
        assertRefused("CYCLE_CHANGE_NOT_SUPPORTED", "MONTHLY->ANNUAL", () -> bed.quote("PRO_Y", 4, MOMENT));
        assertRefused("NO_EFFECTIVE_CHANGE", bed.subscription.id(), () -> bed.quote("basic_m", 2, "2027-04-01T10:00:00Z"));
        assertRefused("CHANGE_OUTSIDE_PERIOD", "2027-04-01", () -> bed.quote("PRO_M", 4, "2027-04-01T10:00:00Z"));
        assertRefused("UNPAID_INVOICE_EXISTS", bed.initialInvoice.id(), () -> bed.quote("BASIC_M", 1, MOMENT));
        bed.paid();
        assertRefused("QUOTA_ALREADY_EXCEEDED", "1001", () -> bed.apply("chg-1", "BASIC_M", 1, MOMENT));
        assertEquals("PRO_M", bed.apply("chg-1", "PRO_M", 4, MOMENT).change().quote().toPlanCode());
    }

    @Test
    void allowsUsageEqualToTheNewQuota() {
        bed.paid();
        bed.fx.usageService.record(new RecordUsageCommand(bed.subscription.id(), "usage-1", "API", 1000L,
                "2027-03-05T12:00:00Z"));
        assertEquals("BASIC_M", bed.quote("BASIC_M", 1, MOMENT).toPlanCode());
    }

    @Test
    void acceptsDatesFromPeriodStartUpToTheDayBeforePeriodEndInUtc() {
        bed.paid();
        assertEquals(31L, bed.quote("PRO_M", 4, "2027-03-01T00:00:00Z").remainingDays());
        assertEquals(1L, bed.quote("PRO_M", 4, "2027-03-31T23:59:59Z").remainingDays());
        assertEquals(LocalDate.of(2027, 3, 18), bed.quote("PRO_M", 4, "2027-03-17T23:30:00-01:00").effectiveDate());
        assertRefused("CHANGE_OUTSIDE_PERIOD", "2027-04-01", () -> bed.quote("PRO_M", 4, "2027-03-31T23:30:00-01:00"));
        assertRefused("CHANGE_OUTSIDE_PERIOD", "2027-02-28", () -> bed.quote("PRO_M", 4, "2027-03-01T00:30:00+01:00"));
    }

    @Test
    void archivedCurrentPlanAllowsOnlySeatChanges() {
        bed.paid();
        bed.fx.planService.deactivate("BASIC_M");
        assertEquals(3, bed.quote("basic_m", 3, MOMENT).toSeats());
        assertRefused("NO_EFFECTIVE_CHANGE", bed.subscription.id(), () -> bed.quote("basic_m", 2, MOMENT));
    }

    @Test
    void matchingReplayReturnsTheStoredChange() {
        bed.paid();
        PlanChange first = bed.apply("chg-1", "PRO_M", 4, MOMENT).change();
        bed.fx.setNow(Instant.parse("2027-03-20T08:00:00Z"));
        for (String moment : new String[] {null, "2027-03-17T23:59:59Z", "2027-03-18T00:30:00+01:00"}) {
            PlanChangeResult replay = bed.apply("chg-1", "pro_m", 4, moment);
            assertTrue(replay.replayed());
            assertEquals(first, replay.change());
        }
        assertEquals(1, bed.fx.planChangeService.history(bed.subscription.id()).size());
        assertEquals(2, bed.invoiceCount());
    }

    @Test
    void replayWithOtherParametersConflictsEvenForAnUnknownPlan() {
        bed.paid();
        bed.apply("chg-1", "PRO_M", 4, MOMENT);
        assertRefused("IDEMPOTENCY_CONFLICT", "chg-1", () -> bed.apply("chg-1", "PRO_M", 4, "2027-03-17T23:30:00-01:00"));
        assertRefused("IDEMPOTENCY_CONFLICT", "chg-1", () -> bed.apply("chg-1", "PRO_M", 5, MOMENT));
        assertRefused("IDEMPOTENCY_CONFLICT", "chg-1", () -> bed.apply("chg-1", "BASIC_M", 4, MOMENT));
        assertRefused("IDEMPOTENCY_CONFLICT", "chg-1", () -> bed.apply("chg-1", "MISSING_M", 4, MOMENT));
        assertRefused("VALIDATION", "targetSeats", () -> bed.apply("chg-1", "PRO_M", 0, MOMENT));
    }

    @Test
    void replayIgnoresStateThatChangedAfterTheChange() {
        bed.paid();
        PlanChange first = bed.apply("chg-1", "BASIC_M", 1, MOMENT).change();
        bed.apply("chg-2", "BASIC_M", 3, MOMENT);
        bed.fx.planService.deactivate("BASIC_M");
        bed.fx.accountService.suspend(bed.account.id());
        bed.fx.subscriptionService.cancel(bed.subscription.id());
        PlanChangeResult replay = bed.apply("chg-1", "BASIC_M", 1, MOMENT);
        assertTrue(replay.replayed());
        assertEquals(first, replay.change());
    }

    @Test
    void refusedChangeLeavesNothingBehindAndKeepsTheKeyUnused() {
        bed.grant("10.00");
        assertRefused("UNPAID_INVOICE_EXISTS", bed.initialInvoice.id(), () -> bed.apply("chg-1", "PRO_M", 4, MOMENT));
        assertEquals(List.of(), bed.fx.planChangeService.history(bed.subscription.id()));
        assertEquals(bed.subscription, bed.current());
        assertEquals("10.00", bed.balance());
        bed.paid();
        assertEquals("PRO_M", bed.apply("chg-1", "PRO_M", 4, MOMENT).change().quote().toPlanCode());
    }

    @Test
    void refusesDatesBeforeTheEffectiveDateOfTheLastAppliedChange() {
        bed.paid();
        bed.grant("1000.00");
        bed.apply("chg-1", "PRO_M", 4, "2027-03-25T10:00:00Z");
        String balance = bed.balance();

        assertRefused("CHANGE_OUTSIDE_PERIOD", "2027-03-24", () -> bed.quote("BASIC_M", 2, "2027-03-24T23:59:59Z"));
        assertRefused("CHANGE_OUTSIDE_PERIOD", "2027-03-24", () -> bed.apply("chg-2", "BASIC_M", 2, "2027-03-24T10:00:00Z"));
        assertEquals(balance, bed.balance());
        assertEquals(1, bed.fx.planChangeService.history(bed.subscription.id()).size());

        assertEquals(LocalDate.of(2027, 3, 25), bed.quote("BASIC_M", 2, "2027-03-25T00:00:00Z").effectiveDate());
        assertEquals("BASIC_M", bed.apply("chg-2", "BASIC_M", 2, "2027-03-25T10:00:00Z").change().quote().toPlanCode());
    }

    @Test
    void windowOfANewPeriodStartsAtItsPeriodStartAfterAChangeOfThePreviousPeriod() {
        bed.paid();
        bed.grant("1000.00");
        bed.apply("chg-1", "PRO_M", 4, "2027-03-25T10:00:00Z");
        bed.fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        bed.fx.invoiceService.closePeriod(bed.subscription.id());
        bed.fx.invoiceService.listByAccount(bed.account.id()).stream()
                .filter(invoice -> invoice.status().name().equals("OPEN"))
                .forEach(invoice -> bed.fx.invoiceService.pay(invoice.id()));

        assertEquals(30L, bed.quote("BASIC_M", 2, "2027-04-01T00:00:00Z").remainingDays());
        assertRefused("CHANGE_OUTSIDE_PERIOD", "2027-03-31", () -> bed.quote("BASIC_M", 2, "2027-03-31T10:00:00Z"));
    }
}
