package dev.tickstage.skill.compiler;

import dev.tickstage.skill.compiler.AttributeSources.Source;
import dev.tickstage.skill.core.Formula;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.tickstage.skill.compiler.AttributeSources.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class AttributeSourcesTest {
    private static Map<String, Source> compile(String yaml) {
        return AttributeSources.compile("config.yml", yaml);
    }

    private static void rejects(String yaml, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(yaml), yaml);
        assertTrue(error.getMessage().matches("config.yml:[1-9][0-9]*:[1-9][0-9]* .*"), error.getMessage());
        assertTrue(error.getMessage().contains(path + ":"), error.getMessage());
    }

    private static void rejectsFields(String fields, String suffix) {
        rejects("attribute-sources:\n  power: {" + fields + "}", "$.attribute-sources.power" + suffix);
    }

    @Test void readsOnlyTheOptionalSectionAndPreservesDefaults() {
        assertEquals(Map.of(), compile("damage-mode: vanilla\nattribute-mapping: {legacy: abc}"));
        assertEquals(Map.of(), compile("attribute-sources: {}"));
        var result = compile("""
                damage-mode: internal
                other: {attribute-sources: 42}
                attribute-sources:
                  power: {service: 'guild:gear', key: 'stats.Power', scale: 0.01, offset: 1}
                  wisdom: {placeholder: '%stats_wisdom%', non-player: 0}
                  speed: {bukkit: 'minecraft:movement_speed'}
                  magic_2: {placeholder: '%X-1.0_魔力:base_2%', scale: -2, offset: -0.25}
                  block: {bukkit: 'my-mod.v2:group/attr.name', scale: 0}
                """);
        assertEquals(Map.of(
                "power", new Source(SERVICE, "guild:gear", "stats.Power", 0.01, 1, null),
                "wisdom", new Source(PLACEHOLDER, null, "%stats_wisdom%", 1, 0, 0d),
                "speed", new Source(BUKKIT, null, "minecraft:movement_speed", 1, 0, null),
                "magic_2", new Source(PLACEHOLDER, null, "%X-1.0_魔力:base_2%", -2, -0.25, null),
                "block", new Source(BUKKIT, null, "my-mod.v2:group/attr.name", 0, 0, null)), result);
        assertThrows(UnsupportedOperationException.class, result::clear);
    }

    @Test void emptyAndCommentOnlyFilesHaveNoAliases() {
        for (String yaml : List.of("", "\n  \n", " # existing config\r\n\n# no mappings yet")) {
            assertEquals(Map.of(), compile(yaml));
            assertEquals(Set.of(), AttributeSources.configuredAliases("config.yml", yaml));
        }
    }

    @Test void settlementIsIndependentOfExplicitAttributeSources() {
        for (var mode : AttributeSources.Mode.values()) {
            var settings = AttributeSources.combat("config.yml", "damage-mode: " + mode.name().toLowerCase(java.util.Locale.ROOT)
                    + "\ncombat-provider: damage\nattribute-sources: {power: {service: gear, key: stats.Power}}");
            assertEquals(mode, settings.mode());
            assertEquals(mode == AttributeSources.Mode.DELEGATED ? "damage" : null, settings.providerId());
            assertEquals("gear", settings.sources().get("power").provider());
            assertThrows(UnsupportedOperationException.class, settings.sources()::clear);
        }
    }

    @Test void rejectsInvalidModesProvidersAndMappingsBeforeLoadingAnySkills() {
        for (String yaml : List.of("damage-mode: unknown", "damage-mode: delegated",
                "damage-mode: mapped\ncombat-provider: Bad", "damage-mode: delegated\ncombat-provider: ''",
                "damage-mode: delegated\ncombat-provider: stats\nattribute-mapping: {power: ' key'}",
                "damage-mode: mapped\ncombat-provider: stats\nattribute-mapping: {bad.key: stat}")) {
            assertThrows(IllegalArgumentException.class, () -> AttributeSources.configuredAliases("config.yml", yaml));
        }
    }

    @Test void legacyMappingsNormalizeToOrdinaryRoutes() {
        var service = AttributeSources.combat("config.yml",
                "damage-mode: mapped\ncombat-provider: gear\nattribute-mapping: {attack: stats.Power}");
        assertEquals(AttributeSources.Mode.INTERNAL, service.mode());
        assertEquals(new Source(SERVICE, "gear", "stats.Power", 1, 0, null), service.sources().get("attack"));
        var papi = AttributeSources.combat("config.yml",
                "damage-mode: placeholder\nattribute-mapping: {attack: '%stats_power%'}");
        assertEquals(AttributeSources.Mode.INTERNAL, papi.mode());
        assertTrue(papi.requirePlaceholders());
        assertEquals(new Source(PLACEHOLDER, null, "%stats_power%", 1, 0, null), papi.sources().get("attack"));
    }

    @Test void attributeAliasesFollowFormulaSyntaxIncludingUncalledFunctionNames() {
        var aliases = compile("""
                attribute-sources:
                  stacks: {service: stats, key: Stacks}
                  resource: {service: stats, key: Resource}
                """);
        var expr = Formula.compileSkill("target.stacks + caster.resource + caster.stacks(ember) + target.resource(mana)");
        assertEquals(Set.of("resource", "stacks"), aliases.keySet());
        assertEquals(expr.attributes(), aliases.keySet());
        for (String alias : List.of("Speed", "a.b", "_x", "2power", "my-stat", "ns:attack"))
            rejects("attribute-sources: {'" + alias + "': {service: stats, key: x}}", "$.attribute-sources." + alias);
    }

    @Test void rejectsInvalidShapesAndDuplicateKeysAtEveryLevel() {
        rejects("[]", "$");
        for (String body : List.of("null", "true", "[]", "abc"))
            rejects("attribute-sources: " + body, "$.attribute-sources");
        rejects("attribute-sources: {}\nattribute-sources: {}", "$.attribute-sources");
        rejects("attribute-sources:\n  power: []", "$.attribute-sources.power");
        rejects("attribute-sources:\n  power: {}\n  power: {}", "$.attribute-sources.power");
        rejectsFields("service: stats, key: a, key: b", ".key");
        rejectsFields("service: stats, key: x, unused: 1", ".unused");
        rejectsFields("service: stats", ".key");
        for (String fields : List.of("", "scale: 1", "service: stats, key: a, placeholder: '%s_a%'",
                "placeholder: '%s_a%', bukkit: vanilla:speed", "service: stats, key: a, bukkit: vanilla:speed"))
            rejectsFields(fields, "");
        for (String fields : List.of("placeholder: '%s_a%'", "bukkit: minecraft:speed"))
            rejectsFields(fields + ", key: a", ".key");
        for (String fields : List.of("service: stats, key: a", "bukkit: minecraft:speed"))
            rejectsFields(fields + ", non-player: 2", ".non-player");
    }

    @Test void validatesServiceIdsAndUtf16KeyBoundaries() {
        for (String id : List.of("Stats", "ns:foo:bad", "a".repeat(97), "null", "false"))
            rejectsFields("service: " + id + ", key: attr", ".service");
        for (String key : List.of("''", "' key'", "'key '", "'\u00a0key'", "\"x\\u0080y\"", "\"a\\tb\"",
                "'a" + "🔥".repeat(64) + "'", "null", "12", "{}"))
            rejectsFields("service: stats, key: " + key, ".key");
        var key = "🔥".repeat(64);
        assertEquals(key, compile("attribute-sources: {a: {service: stats, key: '" + key + "'}}").get("a").key());
    }

    @Test void auraSkillsUsesNamespacedStatIdsAndSharesConversionRules() {
        String yaml = """
                attribute-sources:
                  attack: {auraskills: auraskills/strength, scale: 2, offset: 1, non-player: 0}
                  power: {auraskills: custom_stats/element-power}
                """;
        assertEquals(Map.of(
                "attack", new Source(AURASKILLS, null, "auraskills/strength", 2, 1, 0d),
                "power", new Source(AURASKILLS, null, "custom_stats/element-power", 1, 0, null)), compile(yaml));
        assertEquals(Set.of("attack", "power"), AttributeSources.configuredAliases("config.yml", yaml));
        for (String id : List.of("strength", "x:y", "/key", "foo/", "foo//key", "x/y/z", "foo/Key", "a/b c"))
            rejectsFields("auraskills: '" + id + "'", ".auraskills");
        rejectsFields("auraskills: a/b, placeholder: '%test_value%'", "");
        rejectsFields("auraskills: a/b, key: power", ".key");
    }

    @Test void mythicLibKeepsExactRegistryKeysAndCanCoexistWithAuraSkills() {
        var sources = compile("""
                attribute-sources:
                  strength: {auraskills: auraskills/strength}
                  attack: {mythiclib: ATTACK_DAMAGE}
                  crit_chance: {mythiclib: CRITICAL_STRIKE_CHANCE, scale: 0.01, non-player: 0}
                """);
        assertEquals(new Source(MYTHICLIB, null, "ATTACK_DAMAGE", 1, 0, null), sources.get("attack"));
        assertEquals(new Source(MYTHICLIB, null, "CRITICAL_STRIKE_CHANCE", .01, 0, 0d), sources.get("crit_chance"));
        for (String id : List.of("attack_damage", "FOO BAR", "FOO:BAR", "_", "1", "FOO/BAR"))
            rejectsFields("mythiclib: '" + id + "'", ".mythiclib");
        rejectsFields("mythiclib: ATTACK_DAMAGE, auraskills: a/b", "");
        rejectsFields("mythiclib: ATTACK_DAMAGE, key: attack", ".key");
    }

    @Test void legacyAndExplicitPlaceholdersRequireSingleBoundedTokens() {
        for (String token : List.of("stats", "%stats%", "%stats_%", "%_attack%", " %stats_attack%",
                "%stats_attack% ", "%stats_attack%+1", "%a_b%%c_d%", "%a_{nested}%", "%a_b\n%",
                "%stats_" + "a".repeat(121) + "%")) {
            assertThrows(IllegalArgumentException.class, () -> combatLegacyToken(token), token);
            rejectsFields("placeholder: '" + token + "'", ".placeholder");
        }
        assertEquals("%stats_物理攻击%", combatLegacyToken("%stats_物理攻击%").key());
    }

    private static Source combatLegacyToken(String token) {
        return AttributeSources.combat("config.yml", "damage-mode: placeholder\nattribute-mapping: {attack: '"
                + token + "'}").sources().get("attack");
    }

    @Test void requiresSingleTokensAndFullyQualifiedBukkitNames() {
        for (String token : List.of("%x%", "%_a%", "%x_%", "%s_a%%s_b%", "a%s_a%", "%s_a% + 1", "%s_a b%",
                "%s_{a}%", "%s_" + "a".repeat(125) + "%"))
            rejectsFields("placeholder: '" + token + "'", ".placeholder");
        for (String key : List.of("speed", "minecraft:", ":speed", "m:SPEED", "m:x:y", "a/b:key",
                "m:key name", "MC:key", "m:" + "a".repeat(127)))
            rejectsFields("bukkit: '" + key + "'", ".bukkit");
    }

    @Test void numericFieldsRejectStringsNonfiniteNumbersAndUnderflow() {
        for (String name : List.of("scale", "offset", "non-player")) {
            for (String value : List.of("null", "false", "'1'", ".nan", "-.inf", "[]", "9".repeat(310),
                    "0." + "0".repeat(324) + "1"))
                rejectsFields("placeholder: '%s_a%', " + name + ": " + value, "." + name);
        }
    }
}
