package dev.tickstage.example;

import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static dev.tickstage.skill.paper.api.TickstageSkillApi.Result;

public final class AccountsTest {
    private static void invalid(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException | IllegalStateException expected) { return; }
        throw new AssertionError("Expected rejection");
    }

    public static void main(String[] args) {
        var a = new BridgeAccounts();
        var actor = UUID.randomUUID();
        var other = UUID.randomUUID();
        assert a.level(actor, BridgeAccounts.HOSTED) == 0;
        invalid(() -> a.amount(actor, "mana"));
        invalid(() -> a.grant(actor, 4));
        a.grant(actor, 2);
        a.grant(other, 1);
        assert a.level(actor, BridgeAccounts.HOSTED) == 2;
        assert a.level(actor, "other:skill") == 0;
        assert a.level(other, BridgeAccounts.HOSTED) == 1;
        var initial = a.snapshot(actor);
        var costs = Map.of("mana", 8d, "focus", 1d);
        assert a.canPay(actor, costs) && a.snapshot(actor).equals(initial);
        assert !a.pay(actor, Map.of("mana", 8d, "focus", 6d));
        invalid(() -> a.pay(actor, Map.of("mana", 8d, "missing", 0d)));
        invalid(() -> a.pay(actor, Map.of("mana", Double.NaN)));
        invalid(() -> a.add(actor, "mana", Double.POSITIVE_INFINITY));
        assert a.snapshot(actor).equals(initial);
        assert a.pay(actor, costs);
        assert a.amount(other, "mana") == 40;
        var call = new ExtensionCall(a.signature(), actor, actor, actor, BridgeAccounts.EXTERNAL, 10, 2, 1,
                Map.of("power", 6d), Map.of("element", "frost"));
        a.execute(call);
        assert a.snapshot(actor).equals(new BridgeAccounts.Snapshot(2, 32, 4, 1, 1, 6));
        invalid(() -> a.execute(new ExtensionCall(a.signature(), actor, actor, other, BridgeAccounts.EXTERNAL,
                11, 2, 1, Map.of("power", 6d), Map.of("element", "frost"))));
        assert a.add(actor, "mana", 100) == 40;
        assert a.add(actor, "focus", -10) == 0;
        assert !a.pay(actor, costs) && a.amount(actor, "mana") == 40;

        var granted = new AtomicReference<BooleanSupplier>();
        var api = (TickstageSkillApi) Proxy.newProxyInstance(AccountsTest.class.getClassLoader(),
                new Class<?>[]{TickstageSkillApi.class}, (o, method, parameters) -> {
                    assert method.getName().equals("cast") && parameters.length == 5;
                    assert parameters[3].equals(2);
                    granted.set((BooleanSupplier) parameters[4]);
                    return Result.ACCEPTED;
                });
        assert a.cast(api, actor) == Result.ACCEPTED && granted.get().getAsBoolean();
        a.grant(actor, 1);
        assert !granted.get().getAsBoolean();
        a.grant(actor, 0);
        assert a.cast(api, actor) == Result.NOT_AUTHORIZED;
        a.remove(actor);
        a.grant(actor, 2);
        assert !granted.get().getAsBoolean();
        assert a.cast(api, actor) == Result.ACCEPTED;
        a.close();
        assert !granted.get().getAsBoolean();
        invalid(() -> a.pay(actor, costs));
        invalid(() -> a.execute(call));
        System.out.println("BRIDGE_ACCOUNTS PASS");
    }
}
