package dev.tickstage.skill.paper.api;

import java.util.Map;
import java.util.UUID;

public interface SkillResourceProvider {
    String id();

    double amount(UUID actor, String resource);

    boolean canPay(UUID actor, Map<String, Double> cost);

    boolean pay(UUID actor, Map<String, Double> cost);

    double add(UUID actor, String resource, double delta);
}
