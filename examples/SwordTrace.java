import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.simulation.SkillSimulation;
import java.nio.file.*;
import java.util.*;

/** Run against the actual SDK output and preview JAR. TSV columns never interpolate ticks. */
class SwordTrace {
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        var skills = new HashMap<String, Skill>();
        try (var files = Files.list(Path.of(args[0], "skills"))) {
            for (Path file : files.sorted().toList()) {
                var skill = new SkillCompiler().compile(file.toString(), Files.readString(file));
                skills.put(skill.id(), skill);
            }
        }
        System.out.println("tick\townerX\townerZ\ttargetX\ttargetZ\thealth\thits\tid\tstate\tx\ty\tz");
        try (var sim = new SkillSimulation()) {
            var owner = sim.spawn("blue", 100, 0, 0, 0);
            var enemy = sim.spawn("red", 100, 12, 0, 0);
            sim.setHitbox(enemy, .6, 1.8);
            var engine = sim.engine();
            for (int tick = 0; tick <= 200; tick++) {
                double x = Math.min(tick, 25) * .055;
                double z = 1.6 * Math.sin(tick * .055);
                sim.move(owner, x, 0, 0);
                sim.move(enemy, 12, 0, z);
                if (tick == 128) sim.projectileWorld().addObstacle(new Aabb(new Vec3(6, -2, -5), new Vec3(6.4, 4, 5)));
                if (tick > 0) sim.advance(1);
                String op = switch (tick) {
                    case 0 -> "summon";
                    case 25 -> "line";
                    case 40, 96, 132 -> "attack";
                    case 105 -> "recall";
                    default -> null;
                };
                if (op != null) {
                    var skill = Objects.requireNonNull(skills.get("blades:" + op + "_swords"), op);
                    var result = engine.cast(owner, op.equals("attack") ? enemy : null, skill);
                    if (result != CastResult.ACCEPTED) throw new AssertionError(tick + " " + result);
                }
                var objects = engine.objects(owner, "blades:swords");
                if (objects.size() != (tick == 200 ? 0 : 12)) throw new AssertionError("count " + tick);
                for (var sword : objects) {
                    var p = sword.position();
                    System.out.printf("%d\t%.6f\t0\t12\t%.6f\t%.1f\t%d\t%d\t%s\t%.6f\t%.6f\t%.6f%n",
                            tick, x, z, sim.health(enemy), sim.hits().size(), sword.objectId(), sword.state(), p.x(), p.y(), p.z());
                }
                if (tick == 200) System.out.printf("200\t%.6f\t0\t12\t%.6f\t%.1f\t%d\t0\texpired\t0\t0\t0%n", x, z, sim.health(enemy), sim.hits().size());
                if (tick >= 95 && sim.hits().size() != 12) throw new AssertionError("hits " + tick);
            }
            if (!sim.errors().isEmpty()) throw new AssertionError(sim.errors());
            for (var e : sim.objectEvents()) System.err.println(e);
        }
    }
}
