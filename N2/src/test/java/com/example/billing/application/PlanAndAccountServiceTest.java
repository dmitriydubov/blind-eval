package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.BillingCycle;
import com.example.billing.domain.Plan;
import com.example.billing.domain.PlanTier;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanAndAccountServiceTest {

    @Test
    void createsListsReadsAndDeactivatesPlans() {
        BillingTestFixture fx = new BillingTestFixture();
        Plan starter = fx.planService.create(new CreatePlanCommand(
                "starter_m", "Starter Monthly", "starter", "monthly", "29.00", 1000L, "0.02"));
        fx.planService.create(new CreatePlanCommand(
                "growth_y", "Growth Annual", "GROWTH", "ANNUAL", "300.00", 20000L, "0.01"));

        assertEquals("STARTER_M", starter.code());
        assertEquals(PlanTier.STARTER, starter.tier());
        assertEquals(BillingCycle.MONTHLY, starter.cycle());
        assertTrue(starter.active());

        BillingException dup = assertThrows(BillingException.class, () -> fx.planService.create(
                new CreatePlanCommand("STARTER_M", "Other", "STARTER", "MONTHLY", "10.00", 0L, "0.00")));
        assertEquals(BillingException.Kind.CONFLICT, dup.kind());
        assertEquals("DUPLICATE_PLAN_CODE", dup.code());

        assertEquals("Starter Monthly", fx.planService.getByCode("starter_m").name());
        BillingException missing = assertThrows(BillingException.class, () -> fx.planService.getByCode("UNKNOWN"));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());

        Plan deactivated = fx.planService.deactivate("starter_m");
        assertFalse(deactivated.active());
        assertFalse(fx.planService.getByCode("STARTER_M").active());
        assertFalse(fx.planService.deactivate("STARTER_M").active());

        assertEquals(2, fx.planService.list(false).size());
        assertEquals(1, fx.planService.list(true).size());
        assertEquals("GROWTH_Y", fx.planService.list(true).get(0).code());
    }

    @Test
    void createsSuspendsAndActivatesAccountsWithAuditEvents() {
        BillingTestFixture fx = new BillingTestFixture();
        Account created = fx.accountService.create(new CreateAccountCommand("org-100", "Acme Ltd"));
        assertEquals("org-100", created.externalRef());
        assertEquals(AccountStatus.ACTIVE, created.status());

        BillingException dup = assertThrows(BillingException.class, () ->
                fx.accountService.create(new CreateAccountCommand("org-100", "Another")));
        assertEquals("DUPLICATE_EXTERNAL_REF", dup.code());

        BillingException missing = assertThrows(BillingException.class, () -> fx.accountService.getById("missing"));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());

        assertEquals(AccountStatus.ACTIVE, fx.accountService.activate(created.id()).status());

        Account suspended = fx.accountService.suspend(created.id());
        assertEquals(AccountStatus.SUSPENDED, suspended.status());
        assertEquals(AccountStatus.SUSPENDED, fx.accountService.getById(created.id()).status());

        assertEquals(AccountStatus.SUSPENDED, fx.accountService.suspend(created.id()).status());

        Account reactivated = fx.accountService.activate(created.id());
        assertEquals(AccountStatus.ACTIVE, reactivated.status());
        assertEquals(AccountStatus.ACTIVE, fx.accountService.getById(created.id()).status());

        List<AuditEvent> events = fx.auditService.listByEntity("account", created.id());
        assertEquals(3, events.size());
        assertEquals("ACCOUNT_CREATED", events.get(0).eventType());
        assertEquals("ACCOUNT_SUSPENDED", events.get(1).eventType());
        assertEquals("ACCOUNT_ACTIVATED", events.get(2).eventType());
    }

    @Test
    void suspendingOrActivatingAnUnknownOrganizationIsNotFoundForTheTrimmedId() {
        BillingTestFixture fx = new BillingTestFixture();

        BillingException suspend = assertThrows(BillingException.class, () -> fx.accountService.suspend(" org-404 "));
        assertEquals(BillingException.Kind.NOT_FOUND, suspend.kind());
        assertEquals("org-404", suspend.detail());

        BillingException activate = assertThrows(BillingException.class, () -> fx.accountService.activate("org-404"));
        assertEquals(BillingException.Kind.NOT_FOUND, activate.kind());
        assertEquals("org-404", activate.detail());
        assertTrue(fx.auditService.listByEntity("ACCOUNT", "org-404").isEmpty());
    }
}
