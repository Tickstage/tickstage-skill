package dev.tickstage.skill.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CheckTest {
    @TempDir Path temp;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    private int run(String... args) {
        stdout.reset();
        stderr.reset();
        return Check.run(args, new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
    }

    private String write(String file, String yaml) throws IOException {
        return Files.writeString(temp.resolve(file), yaml).toString();
    }

    @Test void rejectIndirectCommandsAndSharedOwnerReadsAcrossAccessDomains() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        String cfg = write("config.yml", "api-only-skills: [boss:summon]");
        String boss = write("skills/boss.yml", """
                id: boss:summon
                target: self
                release:
                  - set: {key: var.owner.x, value: 1}
                  - spawn: {group: swords, count: 1, lifetime: 1s, initial: hover, verbs: {recall: return}}
                """);
        String user = write("skills/user.yml", "id: user\ntarget: self\nrelease: [{command: {group: swords, verb: recall}}]");
        assertEquals(1, run("--pack", temp.toString()));
        assertTrue(stderr.toString().contains("object group"), stderr::toString);
        assertEquals(1, run("--config", cfg, boss, user));
        assertTrue(stderr.toString().contains("object group"), stderr::toString);
        write("skills/user.yml", "id: boss:user\nrelease: [{damage: var.owner.x}]");
        assertEquals(1, run("--pack", temp.toString()));
        assertTrue(stderr.toString().contains("owner namespace"), stderr::toString);
        write("config.yml", "api-only-skills: [boss:summon, boss:user]");
        assertEquals(0, run("--pack", temp.toString()), stderr::toString);
    }

    @Test void exclusiveIdsMustResolveAndCannotBeBoundByTheHost() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        write("skills/demo.yml", "id: spell\nrelease: [{damage: 2}]");
        write("config.yml", "api-only-skills: [speel]");
        assertEquals(1, run("--pack", temp.toString()));
        assertTrue(stderr.toString().contains("speel"), stderr::toString);
        write("config.yml", "api-only-skills: [spell]");
        assertEquals(0, run("--pack", temp.toString()), stderr::toString);
        write("bindings.yml", "[{trigger: right_click, material: IRON_SWORD, skill: spell}]");
        assertEquals(1, run("--pack", temp.toString()));
        assertTrue(stderr.toString().contains("api-only-skills"), stderr::toString);
    }

    @Test void actionSnapshotLinksStandaloneSkillsPacksAndUnusedSharedEffects() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        String skill = write("skills/demo.yml", """
                id: spell
                release:
                  - extension: {id: 'demo:mark', args: {power: -2}, options: {element: 'frost'}}
                """);
        String snapshot = write("actions.json", """
                {"actions":[{"id":"demo:mark","args":["power"],"options":["element"]}],"version":1}
                """);
        assertEquals(0, run(skill));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("--actions"));
        assertEquals(0, run(skill, "--actions", snapshot));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("OK actions 1"));
        assertEquals(0, run("--pack", temp.toString(), "--actions", snapshot));
        assertEquals(2, run("--actions", snapshot, "--actions", snapshot, skill));
        Files.createDirectory(temp.resolve("fragments"));
        write("fragments/other.yml", "id: unused\neffects: [{extension: {id: 'missing:effect'}}]");
        assertEquals(1, run("--pack", temp.toString(), "--actions", snapshot));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("missing:effect"));
        write("actions.json", """
                {"version":1,"actions":[{"id":"demo:mark","args":["value"],"options":["element"]}]}
                """);
        assertEquals(1, run("--actions", snapshot, skill));
        String error = stderr.toString(StandardCharsets.UTF_8);
        for (String word : java.util.List.of("demo.yml", "demo:mark", "power", "value"))
            assertTrue(error.contains(word), error);
        write("actions.json", """
                {"version":1,"actions":[]}
                """);
        assertEquals(1, run("--actions", snapshot, skill));
    }

    @Test void checksAllFilesAfterErrorsAndAllowsUndefinedResourcesByDefault() throws IOException {
        String first = write("错.yml", "id: first\nrelease: [{delay: 0t}]");
        String second = write("second.yaml", "id: second\ncost: {mana: 50}\nrelease: [{resource: {id: rage, add: 2}}]");
        String third = write("third.yml", "id: third\nrelease: []");
        assertEquals(1, run(first, second, third));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains(first + ":2:"));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains(third + ":2:"));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("OK second"));
        assertEquals(0, run(second));
        assertEquals(1, run(second, second));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("second"));
    }

    @Test void loadsStatusDirectoryAndReportsMissingOrDuplicateStatuses() throws IOException {
        Path directory = Files.createDirectory(temp.resolve("statuses"));
        String skill = write("skill.yml", "id: flame\nrelease: [{status: burn}, {removeStatus: burn}]");
        assertEquals(1, run(skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("burn"));
        write("statuses/burn.yaml", "id: burn\nduration: 5s");
        write("statuses/ignored.txt", "invalid");
        assertEquals(0, run(skill, "--statuses", directory.toString()));
        write("statuses/duplicate.yml", "id: burn\nduration: 1s");
        assertEquals(1, run("--statuses", directory.toString(), skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("burn"));
    }

    @Test void validatesCostsAndNestedReferencesIncludingUnreachableBranches() throws IOException {
        String definitions = write("resources.yml", "mana: {max: 25}");
        String skill = write("storm.yml", """
                id: storm
                cost: {mana: 25}
                release:
                  - repeat:
                      count: 2
                      interval: 1t
                      effects:
                        - projectile:
                            speed: 10
                            range: 12
                            onHit:
                              - if: 'true'
                                then: [{fx: arc}]
                                else: [{resource: {id: rage, add: 1}}]
                """);
        assertEquals(1, run("--resources", definitions, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("rage"));
        write("resources.yml", "mana: {max: 25}\nrage: {max: 5}");
        assertEquals(0, run(skill, "--resources", definitions));
        write("resources.yml", "mana: {max: 24}\nrage: {max: 5}");
        assertEquals(1, run("--resources", definitions, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("mana"));
        write("resources.yml", "{}");
        assertEquals(1, run("--resources", definitions, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("mana"));
    }

    @Test void checksZoneEffectsInStandaloneSkillsPacksAndUnusedFragments() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        String zone = "[{zone: {radius: 3, duration: 1s, interval: 1t, fx: %s, onPulse: [{damage: 1}]}}]";
        var path = write("skills/ring.yml", "id: ring\nrelease: " + zone.formatted("tickstage:boundary"));
        assertEquals(0, run("--pack", temp.toString()));
        write("skills/ring.yml", "id: ring\nrelease: " + zone.formatted("fixture"));
        assertEquals(1, run("--pack", temp.toString()));
        var dir = Files.createDirectory(temp.resolve("effects"));
        assertEquals(1, run("--effects", dir.toString(), path));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("zone.fx 不支持的特效 fixture"));
        try (var sample = getClass().getResourceAsStream("/playback/valid/minimal.fxp.json")) {
            assertNotNull(sample);
            Files.copy(sample, dir.resolve("fixture.fxp.json"));
        }
        assertEquals(0, run("--effects", dir.toString(), path));
        assertEquals(0, run("--pack", temp.toString()));
        Files.createDirectory(temp.resolve("fragments"));
        write("fragments/other.yml", "id: other\neffects: " + zone.formatted("missing"));
        assertEquals(1, run("--pack", temp.toString()));
        String error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("other.yml") && error.contains("zone.fx") && error.contains("missing"), error);
        write("fragments/other.yml", "id: other\neffects: " + zone.formatted("fixture"));
        write("skills/ring.yml", "id: ring\nrelease: [{use: other}]");
        assertEquals(0, run("--pack", temp.toString()));
    }

    @Test void linksImportedEffectsInsidePreparationAndNestedActionsWithOptionalPackHash() throws IOException {
        var dir = Files.createDirectory(temp.resolve("effects"));
        try (var sample = getClass().getResourceAsStream("/playback/valid/minimal.fxp.json")) {
            assertNotNull(sample);
            Files.copy(sample, dir.resolve("example.fxp.json"));
        }
        var skill = write("beam.yml", """
                id: beam
                cost: {mana: 8}
                cast: {duration: 2t, fx: fixture}
                release:
                  - fx: lightning_arc
                  - fx: tickstage:guard_ring
                  - if: "false"
                    then: [{fx: {id: fixture, at: caster}}]
                """);
        assertEquals(0, run("--effects", dir.toString(), "--pack-sha1", "0".repeat(40), skill));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("OK effects 1"));
        assertEquals(1, run("--effects", dir.toString(), "--pack-sha1", "1".repeat(40), skill));
        var pools = write("resources.yml", "mana: {max: 5}");
        assertEquals(1, run("--effects", dir.toString(), "--resources", pools, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("mana"));
        for (String broken : new String[]{
                "cast: {fx: lost, duration: 5t}\nrelease: [{damage: 1}]",
                "release: [{if: 'false', then: [{fx: lost}]}]"}) {
            write("beam.yml", "id: beam\n" + broken);
            assertEquals(0, run(skill));
            assertEquals(1, run("--effects", dir.toString(), skill));
            assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("lost"));
        }
        assertEquals(2, run("--pack-sha1", "a".repeat(40), skill));
        assertEquals(2, run("--effects", dir.toString(), "--pack-sha1", "bad", skill));
        assertEquals(2, run("--effects", dir.toString(), "--pack-sha1", "a".repeat(40), "--pack-sha1", "a".repeat(40), skill));
    }

    @Test void configIsOptionalAndExplicitPathsOverridePackDiscovery() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        String skill = write("skills/fire.yml", "id: fire\nrelease: [{damage: caster.power}]");
        assertEquals(0, run("--pack", temp.toString()));
        String config = write("config.yml", "# no sources yet");
        assertEquals(0, run(skill));
        assertEquals(1, run("--pack", temp.toString()));
        String error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains(skill) && error.contains("power"), error);
        String alt = write("alternate.yml", "attribute-sources: {power: {bukkit: minecraft:attack_damage}}");
        assertEquals(0, run("--pack", temp.toString(), "--config", alt));
        assertEquals(0, run("--config", alt, "--pack", temp.toString()));
        assertEquals(0, run("--config", alt, skill));
        assertEquals(2, run("--config", config, "--config", alt, skill));
        assertEquals(2, run(skill, "--config"));
        assertEquals(1, run(skill, "--config", temp.resolve("missing.yml").toString()));
    }

    @Test void configKeepsUnspecifiedCatalogsOptionalAndDoesNotOverrideOtherChecks() throws IOException {
        String config = write("config.yml", "other-setting: {ignored: [1, 2]}\n");
        String skill = write("combo.yml", """
                id: combo
                cost: {mana: 5}
                release:
                  - fx: unverified
                  - damage: caster.attack + caster.health + target.max_health + target.armor
                  - damage: caster.physical_defense + caster.magic_defense + caster.crit_chance + caster.crit_multiplier
                  - damage: caster.damage_multiplier + caster.damage_reduction + caster.magic_penetration + caster.physical_penetration
                """);
        assertEquals(0, run(skill, "--config", config));
        assertEquals(1, run("--resources", write("resources.yml", "{}"), "--config", config, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("mana"));
        assertEquals(1, run("--config", config, "--effects", Files.createDirectory(temp.resolve("effects")).toString(), skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("unverified"));
    }

    @Test void legacyAliasesDependOnDamageModeAndReportSourcePaths() throws IOException {
        String skill = write("spell.yml", "id: spell\nrelease: [{if: 'false', then: [{heal: caster.wisdom}]}]");
        for (String mode : new String[]{"mapped", "delegated", "placeholder", "vanilla", "internal"}) {
            String config = write("config.yml", "damage-mode: " + mode + "\ncombat-provider: gear\nattribute-mapping: {wisdom: '%stats_wisdom%'}");
            assertEquals(mode.equals("vanilla") || mode.equals("internal") ? 1 : 0, run("--config", config, skill), mode);
        }
        String config = write("config.yml", """
                damage-mode: mapped
                attribute-mapping: {wisdom: stats.Wisdom}
                attribute-sources: {wisdom: {service: gear, key: Wisdom}}
                combat-provider: gear
                """);
        assertEquals(1, run("--config", config, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("config.yml:2:29 $.attribute-mapping.wisdom:"));
        write("config.yml", "damage-mode: placeholder\nattribute-mapping: {wisdom: 'text %x_y%'}");
        assertEquals(1, run("--config", config, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$.attribute-mapping.wisdom:"));
        write("config.yml", "attribute-sources:\n  wisdom: {service: gear, key: Wisdom, scale: '2'}");
        assertEquals(1, run("--config", config, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$.attribute-sources.wisdom.scale:"));
    }

    @Test void configChecksUnusedStatusesAndSharedFragmentsWithTheirFilenames() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        Files.createDirectory(temp.resolve("statuses"));
        Files.createDirectory(temp.resolve("fragments"));
        write("skills/aid.yml", "id: aid\nrelease: [{heal: 1}]");
        write("statuses/ward.yml", "id: ward\nduration: 1s\nmodifiers: [{attribute: barrier, add: 1}]");
        write("fragments/strike.yml", "id: strike\neffects: [{damage: target.ward_power}]");
        assertEquals(0, run("--pack", temp.toString()));
        write("config.yml", "{}");
        assertEquals(1, run("--pack", temp.toString()));
        String error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("ward.yml") && error.contains("barrier"), error);
        String base = "attribute-sources:\n  barrier: {service: gear, key: defense}\n";
        write("config.yml", base);
        assertEquals(1, run("--pack", temp.toString()));
        error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("strike.yml") && error.contains("ward_power"), error);
        write("config.yml", base + "  ward_power: {placeholder: '%stats_power%'}");
        assertEquals(0, run("--pack", temp.toString()));
    }

    @Test void rejectsUnknownFieldsOnSkillsAndBindings() throws IOException {
        var root = temp.toString();
        Files.createDirectory(temp.resolve("skills"));
        write("skills/fire.yml", "id: fire\nclasses: [mage]\nrelease: [{damage: 2}]");
        assertEquals(1, run("--pack", root));
        var error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("fire.yml") && error.contains("classes") && error.contains("unknown field"), error);
        write("skills/fire.yml", "id: fire\nrelease: [{damage: 2}]");
        write("bindings.yml", "- {trigger: right_click, material: STICK, skill: fire, class: mage}");
        assertEquals(1, run("--pack", root));
        error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("bindings.yml") && error.contains("class") && error.contains("unknown field"), error);
    }

    @Test void checksWholePackWithoutCreatingOptionalDirectories() throws IOException {
        var root = temp.toString();
        assertEquals(1, run("--pack", root));
        Files.createDirectory(temp.resolve("skills"));
        assertEquals(1, run("--pack", root));
        var path = write("skills/fire.yaml", "id: fire\nrelease: [{fx: lightning_arc}]");
        assertEquals(0, run("--pack", root));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("OK pack 1"));
        assertFalse(Files.exists(temp.resolve("effects")));
        assertEquals(2, run("--pack", root, path));
        assertEquals(2, run("--pack", root, "--pack", root));
        write("skills/fire.yaml", "id: fire\ncost: {mana: 2}\nrelease: [{fx: missing}]");
        assertEquals(1, run("--pack", root));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("mana"));
        write("resources.yml", "mana: {max: 5}");
        assertEquals(1, run("--pack", root));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("missing"));
        write("skills/fire.yaml", "id: fire\nrelease: [{damage: {amount: 3, type: frost}}]");
        assertEquals(1, run("--pack", root));
        write("skills/fire.yaml", "id: fire\nrelease: [{damage: 3}]");
        Files.createDirectory(temp.resolve("statuses"));
        write("statuses/fire.yml", "id: burn\nduration: 3s\nonFull: {damage: {amount: 1, type: fire}}");
        assertEquals(1, run("--pack", root));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("fire"));
        write("statuses/fire.yml", "id: burn\nduration: 3s");
        write("passives.yml", "[{id: counter, trigger: damaged, skill: nonexistent}]");
        assertEquals(1, run("--pack", root));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("nonexistent"));
        assertEquals(0, run("--pack", root, "--passives", write("alternative.yml", "[]")));
    }

    @Test void packLinksUnusedLocalFragmentsAgainstEachAvailableCatalog() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        write("config.yml", "{}");
        var actions = write("actions.json", """
                {"version":1,"actions":[{"id":"demo:mark","args":["power"],"options":[]}]}
                """);
        for (String effect : new String[]{"resource: {id: spirit, add: 1}", "damage: caster.resource(spirit)",
                "fx: missing", "heal: target.spell_power", "damage: {type: frost, amount: 1}",
                "extension: {id: 'demo:mark', args: {amount: 1}}", "extension: {id: 'demo:missing'}"}) {
            write("skills/ward.yml", """
                    id: ward
                    fragments:
                      spare: [{if: 'false', then: [{%s}]}]
                    release: [{heal: 1}]
                    """.formatted(effect));
            assertEquals(1, run("--pack", temp.toString(), "--actions", actions), effect);
            var message = stderr.toString(StandardCharsets.UTF_8);
            assertTrue(message.contains("ward.yml:3:10 $.fragments.spare:"), message);
        }
    }

    @Test void onlyUnverifiedCustomAttributesProduceANonfatalConfigHint() throws IOException {
        Files.createDirectory(temp.resolve("skills"));
        String root = temp.toString();
        write("skills/test.yml", "id: test\nrelease: [{damage: 'caster.attack + target.magic_defense'}]");
        assertEquals(0, run("--pack", root));
        assertFalse(stdout.toString(StandardCharsets.UTF_8).contains("未核对非内置属性"));
        write("skills/test.yml", "id: test\nrelease: [{damage: 'caster.might + target.focus + target.might'}]");
        assertEquals(0, run("--pack", root));
        var message = stdout.toString(StandardCharsets.UTF_8);
        assertTrue(message.contains("未核对非内置属性 focus, might。可用 --config"), message);
        assertTrue(message.contains("OK pack 1"));
        write("config.yml", """
                attribute-sources:
                  focus: {bukkit: minecraft:max_health}
                  might: {service: gear, key: stats.Power}
                """);
        assertEquals(0, run("--pack", root));
        assertFalse(stdout.toString(StandardCharsets.UTF_8).contains("未核对非内置属性"));
    }

    @Test void loadsSharedFragmentsAndValidatesEvenUnusedDependencies() throws IOException {
        var fragments = Files.createDirectory(temp.resolve("fragments")).toString();
        var skill = write("echo.yml", "id: echo\nrelease: [{use: common:blast}]");
        assertEquals(1, run(skill));
        write("fragments/blast.yml", "id: common:blast\neffects: [{damage: skill.level}]");
        assertEquals(0, run(skill, "--fragments", fragments));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("OK fragments"));
        write("fragments/reward.yml", "id: reward\neffects: [{resource: {id: missing, add: 1}}]");
        var resources = write("resources.yml", "mana: {max: 10}");
        assertEquals(1, run("--fragments", fragments, "--resources", resources, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("missing"));
        assertEquals(2, run("--fragments", fragments, "--fragments", fragments, skill));
    }

    @Test void linksPassivesToSuccessfullyCompiledSkills() throws IOException {
        var skill = write("arc.yml", "id: arc\nrelease: [{damage: 2}]");
        var rules = write("passives.yml", "[{id: shock, trigger: melee_hit, skill: arc}]");
        assertEquals(0, run("--passives", rules, skill));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("OK passives 1"));
        write("passives.yml", "[{id: shock, trigger: melee_hit, skill: unknown}]");
        assertEquals(1, run(skill, "--passives", rules));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$[0].skill"));
        assertEquals(2, run("--passives", rules, "--passives", rules, skill));
    }

    @Test void reportsIoAndDefinitionErrorsWithoutStackTraces() throws IOException {
        var missing = temp.resolve("missing.yml").toString();
        assertEquals(1, run(missing));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains(missing));
        assertEquals(1, run("--statuses", missing, "x.yml"));
        assertEquals(1, run("--resources", missing, "x.yml"));
        String invalid = write("bad.yml", "mana: {max: 0}");
        assertEquals(1, run("--resources", invalid, "x.yml"));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$.mana.max"));
        assertEquals(1, run(write("big.yml", "a".repeat(262145))));
        assertEquals(0, stdout.size());
    }

    @Test void distinguishesHelpAndInvalidUsageFromValidationFailure() {
        assertEquals(0, run("--help"));
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("skill-check.jar"));
        assertEquals(2, run());
        assertEquals(2, run("--unknown"));
        assertEquals(2, run("file.yml", "--statuses"));
        assertEquals(2, run("--resources", "--statuses", "dir", "file.yml"));
        assertEquals(2, run("--resources", "a", "--resources", "b", "file.yml"));
    }

    @Test void comboTimingWarningsAreAdvisoryAndIdentifyTheTransition() throws IOException {
        Files.createDirectories(temp.resolve("combos"));
        String a = write("slash.yml", "id: slash\nrecovery: {duration: 20t}\nrelease: [{damage: 3}]");
        String b = write("finish.yml", "id: finish\nrelease: [{damage: 2}]");
        write("combos/arc.yml", "id: blade:arc\nsteps: [{skill: slash, window: 15t}, {skill: finish}]");
        assertEquals(0, run("--combos", temp.resolve("combos").toString(), a, b));
        String report = stdout.toString(StandardCharsets.UTF_8);
        assertTrue(report.contains("WARN 连招 blade:arc 第 1 段 slash → finish"));
        assertTrue(report.contains("20t"));
        assertTrue(report.contains("OK combos 1"));
    }

    @Test void checksCombosAndBindingsInDependencyOrderAndExplainsRegistryLimit() throws IOException {
        var skill = write("slash.yml", "id: slash\nrelease: [{damage: 2}]");
        var directory = Files.createDirectory(temp.resolve("combos")).toString();
        write("combos/ignored.txt", "garbage");
        write("combos/arc.yaml", "id: blade:arc\nsteps: [{skill: slash}, {skill: slash, window: 0.5s}]");
        var bindings = write("bindings.yml", """
                - {trigger: right_click, material: stick, skill: slash}
                - {trigger: swap_hand, material: FUTURE_ITEM_2, combo: blade:arc}
                """);
        assertEquals(0, run("--bindings", bindings, skill, "--combos", directory));
        String output = stdout.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("OK combos 1 " + directory));
        assertTrue(output.contains("OK bindings 2 " + bindings));
        assertTrue(output.contains("材料键格式"));
        assertTrue(output.contains("Paper"));
        assertEquals(1, run(skill, "--bindings", bindings));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$[1].combo: unknown combo: blade:arc"));
        write("bindings.yml", "[{trigger: swap_hand, material: STICK, skill: absent}]");
        assertEquals(1, run(skill, "--bindings", bindings));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$[0].skill: unknown skill: absent"));
        write("bindings.yml", "[]");
        assertEquals(0, run(skill, "--bindings", bindings));
    }

    @Test void duplicateComboReportsBothFilesAndBrokenStepsRetainSourceLocation() throws IOException {
        var skill = write("slash.yml", "id: slash\nrelease: [{damage: 2}]");
        var directory = Files.createDirectory(temp.resolve("combos")).toString();
        String body = "id: combo\nsteps: [{skill: slash}, {skill: slash}]";
        String first = write("combos/a.yml", body);
        String second = write("combos/b.yaml", body);
        assertEquals(1, run("--combos", directory, skill));
        String error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains(first) && error.contains(second) && error.contains("重复的连招 ID combo"));
        write("combos/b.yaml", "id: other\nsteps: [{skill: slash}, {skill: missing}]");
        assertEquals(1, run("--combos", directory, skill));
        error = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains(second + ":2:") && error.contains("$.steps[1].skill"));
        write("combos/b.yaml", "id: [");
        assertEquals(1, run("--combos", directory, skill));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains(second));
    }

    @Test void rejectsMissingFilesWrongPathTypesRepeatedFlagsAndMalformedBindings() throws IOException {
        String skill = write("slash.yml", "id: slash\nrelease: [{damage: 2}]");
        for (String option : new String[]{"--bindings", "--combos"}) {
            assertEquals(1, run(skill, option, temp.resolve("missing").toString()));
            assertEquals(2, run(skill, option, "one", option, "two"));
            assertEquals(2, run(skill, option));
        }
        assertEquals(1, run(skill, "--combos", skill));
        assertEquals(1, run(skill, "--bindings", temp.toString()));
        var broken = write("bad.yml", "- {trigger: right_click, material: 'minecraft:stick', skill: slash}");
        assertEquals(1, run(skill, "--bindings", broken));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("$[0].material"));
        write("bad.yml", "[");
        assertEquals(1, run(skill, "--bindings", broken));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains(broken));
        assertEquals(0, run("--help"));
        String help = stdout.toString(StandardCharsets.UTF_8);
        assertTrue(help.contains("--combos") && help.contains("--bindings") && help.contains("Paper"));
    }
}
