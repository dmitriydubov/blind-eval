package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.ApiClient.Reply;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Cross-checks an organization's credit balance, credit journal, and invoices through the public HTTP API.
 */
final class LedgerAssertions {

    private LedgerAssertions() {
    }

    /**
     * Replays the journal from zero and asserts that every {@code balanceAfter} matches the running balance, that the
     * balance never goes negative, ends at the account's {@code creditBalance}, and that each invoice's
     * {@code creditApplied} (and its restoration on void) is journaled exactly once.
     */
    static void assertConsistent(ApiClient api, String accountId) {
        Reply credits = api.get("/api/accounts/" + accountId + "/credits");
        assertEquals(200, credits.status());
        BigDecimal running = BigDecimal.ZERO;
        Map<String, List<JsonNode>> appliedByInvoice = new HashMap<>();
        Map<String, List<JsonNode>> restoredByInvoice = new HashMap<>();
        for (JsonNode entry : credits.json()) {
            BigDecimal amount = new BigDecimal(entry.get("amount").asString());
            assertTrue(amount.signum() > 0, "movement amounts are positive");
            String type = entry.get("type").asString();
            running = "INVOICE_APPLIED".equals(type) ? running.subtract(amount) : running.add(amount);
            assertTrue(running.signum() >= 0, "balance never negative");
            assertEquals(0, running.compareTo(new BigDecimal(entry.get("balanceAfter").asString())), "balanceAfter chain");
            assertEquals(false, entry.get("replayed").asBoolean());
            if ("INVOICE_APPLIED".equals(type)) {
                appliedByInvoice.computeIfAbsent(entry.get("referenceId").asString(), k -> new ArrayList<>()).add(entry);
            }
            if ("INVOICE_VOID_RESTORED".equals(type)) {
                restoredByInvoice.computeIfAbsent(entry.get("referenceId").asString(), k -> new ArrayList<>()).add(entry);
            }
        }
        Reply account = api.get("/api/accounts/" + accountId);
        assertEquals(0, running.compareTo(account.money("creditBalance")), "creditBalance equals replayed journal");

        Reply invoices = api.get("/api/accounts/" + accountId + "/invoices");
        int journaledInvoices = 0;
        for (JsonNode invoice : invoices.json()) {
            String id = invoice.get("id").asString();
            BigDecimal subtotal = new BigDecimal(invoice.get("subtotal").asString());
            BigDecimal applied = new BigDecimal(invoice.get("creditApplied").asString());
            BigDecimal total = new BigDecimal(invoice.get("total").asString());
            String status = invoice.get("status").asString();
            assertEquals(0, subtotal.subtract(applied).compareTo(total), "total = subtotal - creditApplied");
            assertTrue(total.signum() >= 0 && applied.signum() >= 0, "non-negative totals");
            if (total.signum() == 0) {
                assertEquals("PAID", status, "fully covered invoices are paid");
            }
            List<JsonNode> appliedEntries = appliedByInvoice.getOrDefault(id, List.of());
            if (applied.signum() > 0) {
                journaledInvoices++;
                assertEquals(1, appliedEntries.size(), "credit applied once to " + id);
                assertEquals(0, applied.compareTo(new BigDecimal(appliedEntries.get(0).get("amount").asString())));
            } else {
                assertTrue(appliedEntries.isEmpty());
            }
            List<JsonNode> restoredEntries = restoredByInvoice.getOrDefault(id, List.of());
            if ("VOID".equals(status) && applied.signum() > 0) {
                assertEquals(1, restoredEntries.size(), "credit restored once for " + id);
                assertEquals(0, applied.compareTo(new BigDecimal(restoredEntries.get(0).get("amount").asString())));
            } else {
                assertTrue(restoredEntries.isEmpty());
            }
        }
        assertEquals(appliedByInvoice.size(), journaledInvoices, "no journal entries for unknown invoices");
    }
}
