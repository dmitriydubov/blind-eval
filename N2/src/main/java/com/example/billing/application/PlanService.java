package com.example.billing.application;

import com.example.billing.domain.BillingCycle;
import com.example.billing.domain.Money;
import com.example.billing.domain.Plan;
import com.example.billing.domain.PlanTier;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages tariff plans and their activation lifecycle.
 */
public class PlanService {

    private final PlanRepository plans;

    public PlanService(PlanRepository plans) {
        this.plans = plans;
    }

    @Transactional
    public Plan create(CreatePlanCommand cmd) {
        Plan plan = validateAndBuild(cmd);
        if (!plans.insertIfAbsent(plan)) {
            throw BillingException.conflict("DUPLICATE_PLAN_CODE", plan.code());
        }
        return plan;
    }

    public Plan getByCode(String rawCode) {
        String code = InputValidator.requireCode(rawCode, "code");
        return plans.findByCode(code).orElseThrow(() -> BillingException.notFound(code));
    }

    public List<Plan> list(boolean activeOnly) {
        return plans.findAll(activeOnly);
    }

    @Transactional
    public Plan deactivate(String rawCode) {
        Plan existing = getByCode(rawCode);
        plans.updateActive(existing.code(), false);
        return new Plan(
                existing.code(),
                existing.name(),
                existing.tier(),
                existing.cycle(),
                existing.basePrice(),
                existing.includedUnits(),
                existing.overageUnitPrice(),
                false
        );
    }

    private static Plan validateAndBuild(CreatePlanCommand cmd) {
        String code = InputValidator.requireCode(cmd.code(), "code");
        String name = InputValidator.requireText(cmd.name(), "name");
        PlanTier tier = InputValidator.requireEnum(cmd.tier(), PlanTier.class, "tier");
        BillingCycle cycle = InputValidator.requireEnum(cmd.cycle(), BillingCycle.class, "cycle");
        Money basePrice = ScalarValidator.requirePositiveMoney(cmd.basePrice(), "basePrice");
        long includedUnits = ScalarValidator.requireNonNegativeLong(cmd.includedUnits(), "includedUnits");
        Money overagePrice = ScalarValidator.requireNonNegativeMoney(cmd.overageUnitPrice(), "overageUnitPrice");
        return new Plan(code, name, tier, cycle, basePrice, includedUnits, overagePrice, true);
    }
}
