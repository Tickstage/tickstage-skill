package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Advisory only. Windows start at acceptance, while recovery and cooldown start at release. */
public final class ComboTiming {
    private ComboTiming() {}

    public static List<String> warnings(Combo combo, Map<String, Skill> registry) {
        var result = new ArrayList<String>();
        var steps = combo.steps();
        for (int i = 0; i + 1 < steps.size(); i++) {
            var step = steps.get(i);
            var skill = registry.get(step.skillId());
            var next = steps.get(i + 1).skillId();
            int delay = 0;
            for (var action : skill.release()) {
                if (action instanceof Action.Delay wait) delay += wait.ticks();
                if (action instanceof Action.Repeat repeat) delay += (repeat.count() - 1) * repeat.intervalTicks();
                // A chain may end early based on live targets. Do not assume a fixed number of hops.
            }
            int lock = Math.max(delay, skill.recoveryTicks());
            if (skill.id().equals(next)) lock = Math.max(lock, skill.cooldownTicks());
            int minimum = skill.windupTicks() + (skill.charge() == null ? 0 : skill.charge().minTicks());
            int automatic = skill.windupTicks() + (skill.charge() == null ? 0 : skill.charge().maxTicks());
            int window = step.windowTicks();
            if (minimum + lock > window || automatic + lock > window) {
                String reason = minimum + lock > window
                        ? "正常完成该段至少需要 " + (minimum + lock) + "t 才能衔接"
                        : "等到自动释放至少需要 " + (automatic + lock) + "t 才能衔接，请提前手动释放或延长窗口";
                result.add("连招 " + combo.id() + " 第 " + (i + 1) + " 段 " + skill.id() + " → " + next
                        + " 的窗口为 " + window + "t，" + reason);
            }
            // Non-adjacent repeats cannot reuse a cooldown until time has passed across all intervening windows.
            for (int j = i + 1; j + 1 < steps.size() && !steps.get(j).skillId().equals(skill.id()); j++) {
                window += steps.get(j).windowTicks();
                if (!steps.get(j + 1).skillId().equals(skill.id())) continue;
                int reuse = minimum + skill.cooldownTicks();
                if (reuse > window) result.add("连招 " + combo.id() + " 第 " + (i + 1) + " 段和第 " + (j + 2)
                        + " 段重复使用 " + skill.id() + "，累计窗口 " + window + "t，正常释放后含冷却至少需要 " + reuse + "t");
            }
        }
        return List.copyOf(result);
    }
}
