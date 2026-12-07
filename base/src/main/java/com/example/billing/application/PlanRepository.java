package com.example.billing.application;

import com.example.billing.domain.Plan;
import java.util.List;
import java.util.Optional;

public interface PlanRepository {

    Optional<Plan> findByCode(String code);

    List<Plan> findAll(boolean activeOnly);

    boolean insertIfAbsent(Plan plan);

    void updateActive(String code, boolean active);
}
