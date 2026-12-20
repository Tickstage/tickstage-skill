import { area, compare, damage, fx, inZone, removeStatus, stacks, status, when, zone, type NamedSkillPack, type Skill } from "../src/index.ts";

const erosion = "eclipse:erosion";
const exposure = "eclipse:exposure";
const channel = "eclipse:channel";
const well = "eclipse:moon_well";

function strike(id: string, name: string, duration: number, cooldown: number, amount: number, radius: number, height: number, angle?: number): Skill {
  const effects = [damage(`${amount} * (1 + 0.5 * ${stacks(erosion)})`, { type: "magic" })];
  return {
    id: "eclipse:" + id, name, target: angle ? "aim" : { type: "point", range: 22 },
    cast: { duration: `${duration}t`, interruptible: id === "totality" },
    cooldown: `${cooldown}t`, recovery: { duration: "9t" },
    release: [area(angle
      ? { at: "caster", target: "mob_players", shape: "sector", radius, height, angle, limit: 12, effects }
      : { at: "point", target: "mob_players", shape: "cylinder", radius, height, limit: 12, effects })],
  };
}

export const eclipse = {
  id: "eclipse", apiOnly: true,
  statuses: [
    { id: erosion, duration: "72000t", maxStacks: 3 },
    { id: exposure, duration: "72000t", maxStacks: 140 },
    { id: channel, duration: "3t", maxStacks: 12 },
  ],
  skills: [
    strike("afterglow", "余烬追猎", 32, 90, 10, 4, 5),
    strike("brand", "烙日星印", 34, 112, 10, 3.4, 5),
    strike("comet", "坠星", 32, 100, 7, 2.6, 5),
    strike("lance", "贯星矛", 24, 68, 11, 16, 6, 26),
    strike("scythe", "弦月回斩", 29, 78, 11, 7, 6, 150),
    strike("totality", "永夜裁决", 64, 180, 24, 16, 9, 360),
    strike("undertow", "逆潮天幕", 42, 138, 14, 12, 7, 245),
    { id: well, name: "月井", target: { type: "point", range: 48 }, release: [
      zone({ at: "point", target: "mob_players", shape: "cylinder", radius: 1.8, height: 3.6,
        duration: "72000t", interval: "2t", limit: 64, sight: false, fx: "tickstage:boundary",
        onEnter: [fx("tickstage:guard_ring")], onExit: [removeStatus(channel)] }),
    ] },
    { id: "eclipse:miasma_pulse", name: "蚀雾", target: "self", release: [
      area({ at: "caster", target: "mob_players", shape: "sphere", radius: 48, limit: 64, sight: false,
        effects: [when(inZone(well), [
          status({ id: channel, stacks: 2 }),
          when(compare(stacks(channel), ">=", 12), [
            when(compare(stacks(erosion), ">", 0), [fx("tickstage:chime"), fx("tickstage:guard_ring")]),
            removeStatus(erosion), removeStatus(exposure),
          ]),
        ], [
          removeStatus(channel),
          when(compare(stacks(erosion), "<", 3), [
            status({ id: exposure, stacks: 2 }),
            when(compare(stacks(exposure), ">=", 140), [status(erosion), removeStatus(exposure)]),
          ]),
        ])],
      }),
    ] },
  ],
} satisfies NamedSkillPack;
