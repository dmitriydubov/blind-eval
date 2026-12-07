package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.PlanRequest;
import com.example.billing.adapter.web.ApiViews.PlanView;
import com.example.billing.application.CreatePlanCommand;
import com.example.billing.application.PlanService;
import com.example.billing.domain.Plan;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for tariff plan administration and lookup.
 */
@RestController
@RequestMapping("/api/plans")
public class PlanController {

    private final PlanService plans;

    public PlanController(PlanService plans) {
        this.plans = plans;
    }

    @PostMapping
    public ResponseEntity<PlanView> create(@RequestBody PlanRequest req) {
        CreatePlanCommand cmd = new CreatePlanCommand(
                req.code(),
                req.name(),
                req.tier(),
                req.cycle(),
                req.basePrice(),
                req.includedUnits(),
                req.overageUnitPrice()
        );
        Plan created = plans.create(cmd);
        return ResponseEntity.status(HttpStatus.CREATED).body(ViewMapper.toPlanView(created));
    }

    @GetMapping
    public List<PlanView> list(@RequestParam(name = "activeOnly", defaultValue = "false") boolean activeOnly) {
        return plans.list(activeOnly).stream().map(ViewMapper::toPlanView).toList();
    }

    @GetMapping("/{code}")
    public PlanView get(@PathVariable("code") String code) {
        return ViewMapper.toPlanView(plans.getByCode(code));
    }

    @PostMapping("/{code}/deactivate")
    public PlanView deactivate(@PathVariable("code") String code) {
        return ViewMapper.toPlanView(plans.deactivate(code));
    }
}
