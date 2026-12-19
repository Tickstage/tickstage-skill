package dev.tickstage.example;

import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;
import dev.tickstage.skill.paper.api.SkillActionProvider;
import dev.tickstage.skill.paper.api.SkillLevelProvider;
import dev.tickstage.skill.paper.api.SkillResourceProvider;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import java.util.*;
import static dev.tickstage.skill.paper.api.TickstageSkillApi.Result;

/** Main-thread, nonpersistent example. No blocking I/O or nested casts from provider callbacks. */
final class BridgeAccounts implements SkillLevelProvider, SkillResourceProvider, SkillActionProvider {
    static final String EXTERNAL = "bridge:external";
    static final String HOSTED = "bridge:hosted";
    private static final ExtensionSignature MARK =
            new ExtensionSignature("bridge:mark", Set.of("power"), Set.of("element"));
    private static final Map<String, Double> MAX = Map.of("mana", 40d, "focus", 5d);
    private final Map<UUID, Account> accounts = new HashMap<>();
    private boolean open = true;

    private static final class Account {
        int level, payments, marks;
        double lastPower;
        final Map<String, Double> balances = new HashMap<>(MAX);
    }

    private Account account(UUID id) {
        if (!open) throw new IllegalStateException("Bridge disabled");
        Account account = accounts.get(id);
        if (account == null) throw new IllegalStateException("No active bridge account for " + id);
        return account;
    }

    void grant(UUID actor, int level) {
        if (!open || level < 0 || level > 3) throw new IllegalArgumentException("Expected an active grant from 0 to 3");
        accounts.computeIfAbsent(Objects.requireNonNull(actor), ignored -> new Account()).level = level;
    }

    void remove(UUID actor) { accounts.remove(actor); }
    void close() { open = false; accounts.clear(); }

    @Override public String id() { return "bridge:local"; }

    @Override public int level(UUID actor, String skill) {
        if (!open) throw new IllegalStateException("Bridge disabled");
        Account a = accounts.get(actor);
        return a != null && (EXTERNAL.equals(skill) || HOSTED.equals(skill)) ? a.level : 0;
    }

    Result cast(TickstageSkillApi api, UUID actor) {
        int authorized = level(actor, EXTERNAL);
        if (authorized == 0) return Result.NOT_AUTHORIZED;
        Account original = account(actor);
        // Hold only a session token. Reconnecting does not restore a stale windup.
        return api.cast(actor, null, EXTERNAL, authorized,
                () -> open && accounts.get(actor) == original && original.level >= authorized);
    }

    private static double maximum(String key) {
        Double bound = MAX.get(key);
        if (bound == null) throw new IllegalArgumentException("Unknown resource " + key);
        return bound;
    }

    @Override public double amount(UUID actor, String resource) {
        maximum(resource);
        return account(actor).balances.get(resource);
    }

    @Override public double add(UUID actor, String resource, double delta) {
        if (!Double.isFinite(delta)) throw new IllegalArgumentException("Non-finite adjustment");
        double next = Math.clamp(amount(actor, resource) + delta, 0, maximum(resource));
        account(actor).balances.put(resource, next);
        return next;
    }

    private boolean purchase(UUID actor, Map<String, Double> cost, boolean debit) {
        Account a = account(actor);
        var prices = Map.copyOf(cost);
        boolean affordable = true;
        for (var price : prices.entrySet()) {
            if (!Double.isFinite(price.getValue()) || price.getValue() < 0)
                throw new IllegalArgumentException("Invalid cost");
            affordable &= amount(actor, price.getKey()) >= price.getValue();
        }
        if (affordable && debit) {
            prices.forEach((key, price) -> a.balances.put(key, a.balances.get(key) - price));
            a.payments++;
        }
        return affordable;
    }

    @Override public boolean canPay(UUID actor, Map<String, Double> cost) { return purchase(actor, cost, false); }
    @Override public boolean pay(UUID actor, Map<String, Double> cost) { return purchase(actor, cost, true); }
    @Override public ExtensionSignature signature() { return MARK; }

    @Override public void execute(ExtensionCall call) {
        if (!MARK.equals(call.signature()) || !"frost".equals(call.options().get("element"))
                || !call.caster().equals(call.target()) || !Set.of(EXTERNAL, HOSTED).contains(call.skillId()))
            throw new IllegalArgumentException("Unexpected bridge mark");
        Account a = account(call.target());
        a.marks++;
        a.lastPower = call.args().get("power");
    }

    record Snapshot(int level, double mana, double focus, int payments, int marks, double lastPower) {}
    Snapshot snapshot(UUID actor) {
        var a = account(actor);
        return new Snapshot(a.level, amount(actor, "mana"), amount(actor, "focus"), a.payments, a.marks, a.lastPower);
    }
}
