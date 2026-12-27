package dev.tickstage.skill.preview;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.simulation.SkillSimulation;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class CombatTape implements SkillSimulation.Trace {
    record Input(int tick,String op,String actor,String value) {}
    record Tape(long seed,int ticks,String boss,Map<String,String> weapons,List<Input> inputs) {}
    record Wave(String mob,int count) {}
    record Phase(String id,double threshold,String timeline,String victoryTimeline,Wave summon) {}
    record Mob(String faction,double health,double damage,List<Phase> phases) {}
    record Scenario(Tape tape,Map<String,Mob> mobs,List<JsonObject> skills,Map<String,Map<String,Integer>> markers) {}
    record Event(long tick,String type,String actor,String value,String target,double amount,boolean crit) {}

    private final List<Event> events=new ArrayList<>();
    private final Map<String,Skill> skills=new TreeMap<>();
    private final Map<String,UUID> actors=new LinkedHashMap<>();
    private final Map<UUID,String> names=new HashMap<>();
    private final Map<String,String> weapons=new TreeMap<>();
    private final Map<String,String> summons=new LinkedHashMap<>();
    private final Map<String,String> targets=new HashMap<>();
    private final Scenario scenario;
    private final SkillSimulation world;
    private final SkillEngine engine;
    private final Mob boss;
    private int phase;
    private boolean finished;
    private final List<Long> tickNanos=new ArrayList<>();

    CombatTape(Scenario scenario) {
        this.scenario=scenario;
        var tape=scenario.tape;
        boss=Objects.requireNonNull(scenario.mobs.get(tape.boss));
        world=SkillSimulation.builtin(tape.seed);
        engine=world.engine();
        var compiler=new SkillCompiler();
        for (var raw:scenario.skills) {
            var skill=compiler.compile("tape.yml",raw.toString());
            skills.put(skill.id(),skill);
        }
        weapons.putAll(tape.weapons);
        int index=0;
        for (var name:weapons.keySet()) spawn(name,"player_ally",100,0,index++);
        UUID id=spawn("boss",boss.faction,boss.health,6,0);
        world.setRole(id,SkillSimulation.Role.MONSTER);
        world.bindModel(id,new SkillSimulation.Rig() {
            public Vec3 locator(String name,long tick) { return null; }
            public CombatAnimation animation(String clip) {
                var marks=scenario.markers.get(clip);
                if (marks==null) return null;
                return new CombatAnimation() {
                    public int releaseTick() { return marks.get("release"); }
                    public int hitTick() { return marks.get("hit"); }
                    public int endTick() { return marks.get("end"); }
                    public boolean start() { return true; }
                    public boolean active() { return true; }
                    public void close() {}
                };
            }
        });
        world.trace(this);
        engine.observeCasts(null,this::transition);
    }

    private UUID spawn(String name,String team,double health,double x,double z) {
        UUID id=world.spawn(team,health,x,0,z);
        world.setRole(id,team.equals("player_ally")?SkillSimulation.Role.PLAYER:SkillSimulation.Role.MONSTER);
        if (actors.putIfAbsent(name,id)!=null) throw new IllegalArgumentException("Duplicate actor "+name);
        names.put(id,name);
        return id;
    }

    private void emit(String type,String actor,String value) {
        events.add(new Event(engine.currentTick(),type,actor,value,null,0,false));
    }
    public void timeline(String id,UUID actor,boolean cancelled) {
        emit(cancelled?"timeline_cancel":"timeline_start",names.get(actor),id);
    }
    public void skipped(UUID actor,UUID target) { emit("faction_skip",names.get(actor),names.get(target)); }
    public void damage(SkillSimulation.Hit hit) {
        var d=hit.request();
        for (String type:List.of("hit_check","damage"))
            events.add(new Event(hit.tick(),type,names.get(d.caster()),d.skillId(),names.get(d.target()),hit.healthLost(),d.critical()));
    }

    private void summon(String name,String template,int offset) {
        var mob=scenario.mobs.get(template);
        boolean allied=mob.faction.equals("player_ally");
        spawn(name,mob.faction,mob.health,allied?4:5,offset);
        summons.put(name,template);
        emit("summon_spawn",name,template);
    }

    private void transition(CastStatus status) {
        var h=status.handle();
        var actor=names.get(h.owner());
        var skill=skills.get(h.skillId());
        if (skill==null) return;
        if (status.phase()==CastStatus.Phase.PREPARING && skill.charge()!=null) emit("charge_start",actor,h.skillId());
        if (status.phase()==CastStatus.Phase.RELEASED) {
            if (skill.charge()!=null) emit("charge_release",actor,h.skillId());
            emit("cast_confirm",actor,h.skillId());
            var ctx=skill.preparation().context();
            if (ctx!=null && !ctx.summon().isEmpty()) summon(actor+"_ally",ctx.summon(),1);
        } else if (status.endedAt()>=0 && status.releasedAt()<0) {
            if (skill.charge()!=null) emit("charge_cancel",actor,h.skillId());
            emit("cast_reject",actor,status.phase().name());
        }
    }

    private Phase current() { return boss.phases.get(phase); }

    private List<String> bar(String actor) {
        var slots=new TreeMap<Integer,Skill>();
        for (var s:skills.values()) {
            var c=s.preparation().context();
            if (c==null || !c.boss().isEmpty() && !c.boss().equals(scenario.tape.boss)) continue;
            if (c.matches(weapons.get(actor),"",current().id))
                slots.merge(c.slot(),s,(a,b)->a.preparation().context().phase().isEmpty() && !c.phase().isEmpty()?b:a);
        }
        return slots.values().stream().map(Skill::id).toList();
    }

    private void phaseStart() {
        emit("phase_change","boss",current().id);
        if (current().timeline!=null) emit("timeline_start","boss",current().timeline);
        for (var name:weapons.keySet()) emit("bar_switch",name,String.join(",",bar(name)));
        var wave=current().summon;
        if (wave!=null) for (int i=0;i<wave.count;i++) summon(wave.mob+i,wave.mob,i*2-1);
    }

    private void settle() {
        double hp=world.health(actors.get("boss"));
        if (hp<=0) {
            finished=true;
            if (current().timeline!=null) emit("timeline_cancel","boss",current().timeline);
            if (current().victoryTimeline!=null) emit("timeline_start","boss",current().victoryTimeline);
            for (var actor:weapons.keySet()) emit("bar_switch",actor,"");
        } else if (phase+1<boss.phases.size() && hp<=boss.health*boss.phases.get(phase+1).threshold) {
            if (current().timeline!=null) emit("timeline_cancel","boss",current().timeline);
            phase++;
            phaseStart();
        }
        for (var name:List.copyOf(summons.keySet())) if (finished || !world.active(actors.get(name))) {
            emit("summon_despawn",name,summons.remove(name));
            world.remove(actors.remove(name));
        }
    }

    private void input(Input input) {
        String actor=input.actor, value=input.value;
        var id=Objects.requireNonNull(actors.get(actor),"Unknown actor "+actor);
        emit("input",actor,input.op+" "+Objects.toString(value,""));
        switch (input.op) {
            case "swap" -> {
                if (!weapons.containsKey(actor)) throw new IllegalArgumentException("Not a player");
                if (engine.chargeTicks(id)>=0) engine.cancel(id);
                weapons.put(actor,value);
                emit("bar_switch",actor,String.join(",",bar(actor)));
            }
            case "target" -> targets.put(actor,Objects.requireNonNull(value));
            case "dodge" -> {
                if (engine.chargeTicks(id)>=0) engine.cancel(id);
                world.move(id,0,0,Double.parseDouble(value));
            }
            case "interrupt" -> engine.interrupt(id);
            case "hold" -> {
                if (engine.chargeTicks(id)<0) throw new IllegalArgumentException("Not charging");
            }
            case "release" -> {
                var result=engine.release(id);
                if (result==CastResult.TOO_EARLY) engine.cancel(id);
                else if (result==CastResult.NOT_CHARGING) emit("cast_reject",actor,result.name());
            }
            case "melee" -> {
                var mob=scenario.mobs.get(summons.get(actor));
                UUID victim=Objects.requireNonNull(actors.get(value));
                if (!world.canTarget(id,id,victim,3)) {
                    if (world.areas().allied(id,victim)) skipped(id,victim);
                    else emit("hit_check",actor,"melee");
                } else world.damage(new DamageRequest(id,victim,"melee",mob.damage,"physical"));
            }
            case "press" -> {
                var skill=Objects.requireNonNull(skills.get(value),"Unknown skill "+value);
                var target=actors.get(targets.getOrDefault(actor,"boss"));
                if (target!=null && !id.equals(target)) {
                    var dir=world.position(target).subtract(world.position(id));
                    if (dir.length()>0) world.face(id,dir.x(),dir.y(),dir.z());
                }
                emit("cast_request",actor,value);
                var result=engine.castChecked(id,skill.needsNoEntity()||skill.selfTarget()?null:target,skill,1,()->{
                    if (actor.equals("boss")) return skill.preparation().context()==null;
                    return weapons.containsKey(actor) && bar(actor).contains(value)
                            && (skill.preparation().context().summon().isEmpty() || !summons.containsKey(actor+"_ally"));
                });
                if (result!=CastResult.ACCEPTED) emit("cast_reject",actor,result.name());
            }
            default -> throw new IllegalArgumentException("Unknown input "+input.op);
        }
    }

    List<Event> run() {
        try (world) {
            var tape=scenario.tape;
            if (tape.ticks<1 || tape.ticks>72000 || tape.inputs.size()>4096) throw new IllegalArgumentException("Tape limit");
            int index=0;
            phaseStart();
            for (int tick=0;tick<=tape.ticks && !finished;tick++) {
                long started=System.nanoTime();
                if (tick>0) { engine.tick(); settle(); }
                while (!finished && index<tape.inputs.size() && tape.inputs.get(index).tick==tick) {
                    input(tape.inputs.get(index++));
                    settle();
                }
                tickNanos.add(System.nanoTime()-started);
            }
            if (!finished && index<tape.inputs.size() || !world.errors().isEmpty()) throw new IllegalArgumentException("Invalid tape "+world.errors());
            emit("end","boss",finished?"defeated":"timeout");
            return List.copyOf(events);
        }
    }

    public static void main(String[] args) {
        var gson=new Gson();
        var data=gson.fromJson(new InputStreamReader(System.in,StandardCharsets.UTF_8),Scenario.class);
        var combat=new CombatTape(data);
        var events=combat.run();
        if (args.length>0 && args[0].equals("--profile")) {
            var times=combat.tickNanos;
            times.sort(Long::compare);
            int index=(int)Math.ceil(times.size()*.95)-1;
            System.out.println(gson.toJson(Map.of("events",events,"p95Micros",times.get(index)/1000.0,
                    "maxMicros",times.getLast()/1000.0,"samples",times.size())));
        } else System.out.println(gson.toJson(events));
    }
}
