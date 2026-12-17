package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Immutable access rules for one skill catalog. An empty class set denotes shared access. */
public final class ClassAccess {
    private final Set<String> ids;
    private final Map<String, Skill> skills;
    private final Map<String, Set<String>> combos;
    private final Map<String, Set<String>> resources;

    private ClassAccess(Set<String> ids, Map<String, Skill> skills, Map<String, Set<String>> combos) {
        this.ids = Set.copyOf(ids);
        this.skills = Map.copyOf(skills);
        this.combos = Map.copyOf(combos);
        resources = ids.isEmpty() ? Map.of() : resourceUsers(skills);
    }

    private static Map<String, Set<String>> resourceUsers(Map<String, Skill> skills) {
        var shared = new HashSet<String>();
        var users = new HashMap<String, Set<String>>();
        for (var skill : skills.values()) {
            if (skill.classes().isEmpty()) shared.addAll(skill.referencedResources());
            else for (String key : skill.referencedResources())
                users.computeIfAbsent(key, ignored -> new HashSet<>()).addAll(skill.classes());
        }
        users.keySet().removeAll(shared);
        users.replaceAll((key, classes) -> Set.copyOf(classes));
        return Map.copyOf(users);
    }

    /** Presentation only. Shared and standalone accounts remain visible, including before class selection. */
    public boolean showsResource(String classId, String resource) {
        var users = resources.get(resource);
        return users == null || classId != null && users.contains(classId);
    }

    public static ClassAccess link(Map<String, Skill> skills, Map<String, Combo> combos) {
        var ids = new HashSet<String>();
        for (var skill : skills.values()) ids.addAll(skill.classes());
        var access = new HashMap<String, Set<String>>();
        combos.forEach((id, combo) -> access.put(id, intersection(combo, skills)));
        return new ClassAccess(ids, skills, access);
    }

    private static Set<String> intersection(Combo combo, Map<String, Skill> skills) {
        Set<String> allowed = null;
        for (var step : combo.steps()) {
            var skill = skills.get(step.skillId());
            if (skill == null) throw new IllegalArgumentException("连招 " + combo.id() + " 引用了未知技能 " + step.skillId());
            if (skill.classes().isEmpty()) continue;
            if (allowed == null) allowed = new HashSet<>(skill.classes());
            else allowed.retainAll(skill.classes());
            if (allowed.isEmpty())
                throw new IllegalArgumentException("连招 " + combo.id() + " 到技能 " + step.skillId() + " 时没有共同职业");
        }
        return allowed == null ? Set.of() : Set.copyOf(allowed);
    }

    public Set<String> ids() { return ids; }

    public boolean allowsSkill(String classId, String skillId) {
        var skill = skillId == null ? null : skills.get(skillId);
        return skill != null && skill.allowsClass(classId);
    }

    public boolean allowsCombo(String classId, String comboId) {
        var allowed = comboId == null ? null : combos.get(comboId);
        return allowed != null && (allowed.isEmpty() || classId != null && allowed.contains(classId));
    }

    public void validateBindings(Map<BindingCompiler.Input, BindingCompiler.Binding> bindings) {
        bindings.forEach((input, binding) -> {
            String id = input.classId();
            // A fallback can point at a restricted skill. Authorization happens when the player uses it.
            if (id != null && !ids.contains(id))
                throw new IllegalArgumentException(input.trigger() + " " + input.material() + " 绑定了未知职业 " + id);
            String reference = binding.skill();
            boolean allowed = switch (binding.operation()) {
                case SKILL -> reference != null && (id == null ? skills.containsKey(reference) : allowsSkill(id, reference));
                case COMBO -> reference != null && (id == null ? combos.containsKey(reference) : allowsCombo(id, reference));
                case RELEASE, INTERRUPT -> true;
            };
            if (!allowed) {
                String owner = id == null ? "公共绑定" : "职业 " + id;
                throw new IllegalArgumentException(input.trigger() + " " + input.material() + " " + owner
                        + " 不能使用 " + binding.operation() + " " + reference);
            }
        });
    }
}
