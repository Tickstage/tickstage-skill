package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.object.ObjectEvent;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DamageWatchTest {
    private final UUID actor = UUID.randomUUID(), target = UUID.randomUUID();
    private final DamageWatch watch = new DamageWatch();
    private final DamageRequest hit = new DamageRequest(actor, target, "arc", 9.5, "magic");

    @Test void countsContactsAndConfirmedLossIndependentlyAcrossTheWholeWindow() {
        watch.start(actor);
        for (int i = 0; i < 15; i++) {
            watch.contact(new ObjectEvent(1, i, actor, "swords", ObjectEvent.Kind.HIT, "return", null));
            watch.completed(hit, 4, i % 5 == 0 ? new DamageResult(DamageResult.Outcome.APPLIED, 4) : DamageResult.unknown());
        }
        watch.contact(new ObjectEvent(1, 99, target, "swords", ObjectEvent.Kind.HIT, "return", null));
        watch.contact(new ObjectEvent(1, 99, actor, "swords", ObjectEvent.Kind.BLOCKED, "return", null));
        assertTrue(watch.describe().getFirst().contains("对象碰撞 15  伤害提交 15  确认扣血 3 次共 12.000  未知 12"));
        watch.start(actor);
        assertTrue(watch.describe().getFirst().contains("对象碰撞 0  伤害提交 0"));
    }

    @Test void tracesOnlyTheSelectedCasterAndSeparatesExternalHealthLossFromTheSubmittedAmount() {
        watch.completed(hit, 7, DamageResult.unknown());
        assertEquals(1, watch.describe().size());
        watch.start(target);
        watch.completed(hit, 7, DamageResult.unknown());
        assertEquals(1, watch.describe().size());
        watch.start(actor);
        watch.completed(hit, 9.5, new DamageResult(DamageResult.Outcome.APPLIED, 9.652));
        watch.completed(hit, 0, new DamageResult(DamageResult.Outcome.IMMUNE, 0));
        watch.completed(hit, 6, DamageResult.unknown());
        var lines = watch.describe();
        assertTrue(lines.get(1).contains("公式 9.500  提交 9.500  掉血 9.652"));
        assertTrue(lines.get(2).contains("未提交  掉血 免疫"));
        assertTrue(lines.get(3).contains("提交 6.000  掉血 未知"));
        watch.clear();
        assertEquals(1, watch.describe().size());
    }

    @Test void limitsSamplesAndExpiresEvenWithoutAnyInputOrHits() {
        watch.start(actor);
        for (int i = 0; i < 199; i++) watch.tick();
        for (int i = 1; i <= 13; i++) watch.completed(hit, i, DamageResult.unknown());
        watch.tick();
        watch.completed(hit, 99, DamageResult.unknown());
        var lines = watch.describe();
        assertEquals(13, lines.size());
        assertTrue(lines.getFirst().contains("12 / 13"));
        assertTrue(lines.get(1).contains("提交 2.000"));
        assertTrue(lines.getLast().contains("提交 13.000"));
        for (int i = 200; i < 1200; i++) watch.tick();
        assertEquals(1, watch.describe().size());
    }
}
