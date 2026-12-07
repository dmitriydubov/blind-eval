package com.example.billing.application;

import java.time.LocalDate;

/**
 * Terms a repeated plan change must match to be a replay: normalized target plan, seats and UTC effective date.
 */
record PlanChangeTerms(
        String planCode,
        int seats,
        LocalDate effectiveDate
) {
}
