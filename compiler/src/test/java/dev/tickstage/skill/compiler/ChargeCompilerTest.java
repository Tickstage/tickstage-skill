package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Charge;
import dev.tickstage.skill.core.Skill;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChargeCompilerTest {
    private Skill compile(String fields) {
        return new SkillCompiler().compile("shot.yml", "id: shot\n" + fields + "\nrelease: [{damage: 8}]");
    }

    private void rejects(String fields, String path) {
        var error = assertThrows(IllegalArgumentException.class, () -> compile(fields), fields);
        assertTrue(error.getMessage().contains("shot.yml:2:"), error.getMessage());
        assertTrue(error.getMessage().contains("$." + path + ":"), error.getMessage());
    }

    @Test void absentFieldsAndDefaultsAreIndependent() {
        var plain = compile("");
        assertNull(plain.charge());
        assertEquals(0, plain.recoveryTicks());
        var charged = compile("charge: {max: 1t}");
        assertEquals(new Charge(0, 1, 1), charged.charge());
        assertEquals(0, charged.recoveryTicks());
        var recovery = compile("recovery: {duration: 0t}");
        assertNull(recovery.charge());
        assertEquals(0, recovery.recoveryTicks());
    }

    @Test void keepsAllFourDurationsSeparateAndAcceptsExactBounds() {
        var skill = compile("""
                cast: {duration: 4t, interruptible: false}
                charge: {min: 0.1s, max: 2s, maxScale: 2.5}
                recovery: {duration: 6t}
                cooldown: 1m
                """);
        assertEquals(4, skill.windupTicks());
        assertFalse(skill.interruptible());
        assertEquals(new Charge(2, 40, 2.5), skill.charge());
        assertEquals(6, skill.recoveryTicks());
        assertEquals(1200, skill.cooldownTicks());
        var limit = compile("charge: {min: 60m, max: 72000t, maxScale: 16}\nrecovery: {duration: 60m}");
        assertEquals(new Charge(72000, 72000, 16), limit.charge());
        assertEquals(72000, limit.recoveryTicks());
    }

    @Test void invalidDurationAndScalePointToTheirOwnField() {
        for (String max : new String[]{"0t", "-1t", "0.01s", "72001t", "1", "null"})
            rejects("charge: {max: " + max + "}", "charge.max");
        for (String min : new String[]{"-1t", "3t", "0.01s", "true"})
            rejects("charge: {min: " + min + ", max: 2t}", "charge.min");
        for (String factor : new String[]{"0", "0.999999999999999999", "16.000000000000001", "17", ".nan", "'2'"})
            rejects("charge: {max: 1t, maxScale: " + factor + "}", "charge.maxScale");
        for (String duration : new String[]{"-1t", "0.01s", "72001t", "1.0t", "6"})
            rejects("recovery: {duration: " + duration + "}", "recovery.duration");
    }

    @Test void rejectsMalformedSectionsUnknownFieldsAndDuplicateKeys() {
        rejects("charge: 1s", "charge");
        rejects("charge: {min: 1t}", "charge.max");
        rejects("charge: {max: 1t, scale: 2}", "charge.scale");
        rejects("charge: {max: 1t, max: 2t}", "charge.max");
        rejects("recovery: 5t", "recovery");
        rejects("recovery: {}", "recovery.duration");
        rejects("recovery: {duration: 1t, max: 2t}", "recovery.max");
    }
}
