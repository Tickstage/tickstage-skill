import { MAX_TICKS, MAX_PATH_FRAMES, PATH_RADIUS, areaSorts, areaTargets, volumes } from "./validation.ts";
import { compare } from "./condition.ts";
import { defaultMotion } from "./group.ts";
import { controls, formationFields, flightStates, impactKeys, motionBounds, pathEasings } from "./objects.ts";
import type { Action } from "./types.ts";

export interface Parameter {
  type: string;
  required: boolean;
  min?: number;
  max?: number;
  exclusiveMin?: number;
  values?: readonly string[];
  description?: string;
}

export interface Mechanism {
  description: string;
  fields: Record<string, Parameter>;
  restrictions: string[];
  example: Action;
}

type PrimaryKey<A> = A extends { if: unknown } ? "if" : A extends Action ? keyof A : never;
function action(description: string, fields: Record<string, Parameter>, example: Action,
                ...restrictions: string[]): Mechanism {
  return { description, fields, example, restrictions };
}
function field(type: string, required = false, options: Partial<Parameter> = {}): Parameter {
  return { type, required, ...options };
}
const id = field("identifier", true);
const amount = field("formula", true);
const ticks = field("duration", true, { min: 1, max: MAX_TICKS, description: "时长换算为整数刻，支持 t、s、m。" });
const effects = field("immediate[]", true, { min: 1, max: 16 });
const recipient = field("enum", false, { values: ["caster", "target"] });
const distance = field("number", false, { exclusiveMin: 0, max: 64 });
const motion = {
  distance: field("number", true, { exclusiveMin: 0, max: 32 }),
  duration: field("duration", false, { min: 1, max: 200 }),
  easing: field("enum", false, { values: pathEasings }),
};
const dimensions = "球体需 radius，圆柱需 radius、height，盒子需 width、height、depth。";
const area = {
  shape: field("enum", false, { values: volumes }),
  at: field("enum", false, { values: ["caster", "target", "point"] }),
  target: field("enum", false, { values: areaTargets }),
  limit: field("integer", false, { min: 1, max: 64 }), sight: field("boolean"),
  sort: field("enum", false, { values: areaSorts, description: "按距离或剩余生命百分比排序。" }),
  where: field("condition", false, { description: "限制人数前按候选者判定。" }),
  width: distance, height: distance, depth: distance, radius: distance,
};
const writes = { key: field("variable", true), value: amount };
const control = "只在 release 顶层使用，一个技能最多一个 spawn 或 command，前面只能是 set 或 add。";
const variable = "release 顶层写 var.cast.<名称> 或 var.owner.<名称>，spawn.onDamage 及其条件分支仅写 var.object.<名称>。每域最多 64 个非零值，绝对值不超过 10 亿。";
const fragment = { id, args: field("map<formula>") };
const hit = [{ damage: 4 }];
const motionDescriptions: Record<keyof typeof motionBounds, string> = {
  radius: "环绕半径，格", height: "相对高度，格", spin: "角速度，度/刻", speed: "每刻移动格数",
  range: "索敌与追击距离，格", collision: "碰撞半径，格", damage: "单次物理伤害", stagger: "同组相邻对象发射间隔，刻",
};
const moving = Object.fromEntries((Object.keys(motionBounds) as (keyof typeof motionBounds)[]).map(key => {
  const [min, max] = motionBounds[key];
  return ["motion." + key, field(key === "stagger" ? "integer" : "number", true,
    { min, max, description: motionDescriptions[key] })];
}));

export const mechanismCatalog: { version: 1; actions: Record<PrimaryKey<Action>, Mechanism> } = {
  version: 1,
  actions: {
    spawn: action("创建独立技能对象", {
      group: id, count: field("integer", true, { min: 1, max: 64 }), lifetime: ticks,
      initial: field("identifier", true, { description: "运动对象只能从 orbit 或 guard 开始。" }),
      verbs: field("map<state>", true, { max: 32, description: "运动状态可选 " + flightStates.join("、") }),
      motion: field("mapping"), ...moving,
      ...Object.fromEntries(Object.entries(controls).map(([name, value]) =>
        ["motion." + name, { ...value, required: false }])),
      maxTargets: field("integer", false, { min: 1, max: 8, description: "分配目标数量上限，默认 1" }),
      retarget: field("boolean", false, { description: "目标失效后尝试重新锁定" }),
      "motion.stages": field("mapping[]", false, { min: 1, max: 8, description: "按列阵后的相对 tick 切换 formation，过渡不可重叠。" }),
      "motion.formation": field("mapping", false, { description: "独立编队布局，提供时内部字段全部必填。" }),
      ...Object.fromEntries(Object.entries(formationFields).map(([name, value]) =>
        ["motion.formation." + name, { ...value, required: true }])),
      "motion.path": field("keyframe[]", false, { min: 2, max: MAX_PATH_FRAMES, description: "环绕、警戒和归队槽位的局部轨迹，首尾相同循环，否则保持末帧。" }),
      "motion.path[].tick": field("integer", true, { min: 0, max: MAX_TICKS, description: "首帧为 0，随后严格递增。" }),
      "motion.path[].local": field("vec3", true, { min: -PATH_RADIUS, max: PATH_RADIUS, description: "沿施法者右、上、前方向的格数，多对象按槽位旋转。" }),
      "motion.path[].easing": field("enum", false, { values: pathEasings }),
      "motion.path[].c1": field("vec3", false, { min: -PATH_RADIUS, max: PATH_RADIUS, description: "到达该帧的三次贝塞尔曲线第一个绝对局部控制点。" }),
      "motion.path[].c2": field("vec3", false, { min: -PATH_RADIUS, max: PATH_RADIUS, description: "与 c1 同时指定的第二个绝对局部控制点。" }),
      onDamage: field("immediate[]", false, { min: 1, max: 8,
        description: "对象每次确认扣血后触发，set/add 仅写 var.object.*。允许 " + impactKeys.join("、") + "。" }),
    }, { spawn: { group: "demo:orbs", count: 4, lifetime: "8s", initial: "orbit",
      verbs: { attack: "seek", recall: "return", arm: "guard" }, motion: defaultMotion } },
    control, "提供 motion 时仅 path、formation、stages、aimTicks、acceleration、turn、tip 可选。省略 motion 时仅切换逻辑状态。",
    "path 首帧只能为 linear 且没有控制点，其余帧 c1、c2 同时填写或同时省略。",
    "onDamage 需要正数 motion.damage，if 最多四层，含两个分支总计不超过 16 条动作，禁止伤害、位移、投射物和片段调用。"),
    command: action("控制同一施法者的对象组", { group: id, verb: id },
      { command: { group: "demo:orbs", verb: "attack" } }, control, "指令须由组定义。seek 需要敌方目标。"),
    set: action("设置运行时变量", writes, { set: { key: "var.cast.power", value: "skill.level * 2" } }, variable),
    add: action("累加运行时变量", writes, { add: { key: "var.owner.count", value: 1 } }, variable),
    damage: action("造成伤害", { amount, type: field("identifier"), lifeSteal: field("number", false, { min: 0, max: 1 }),
      onDamage: { ...effects, required: false } }, { damage: { amount: 4, type: "physical" } }, "可直接传公式。不能以自身为伤害目标。"),
    heal: action("恢复生命", { amount, target: recipient }, { heal: { amount: 3, target: "caster" } }, "默认治疗自己，可直接传公式。"),
    fx: action("播放特效", { id, at: field("enum", false, { values: ["caster", "target", "origin", "point"] }) },
      { fx: { id: "tickstage:guard_ring", at: "caster" } }, "tickstage:boundary 仅用于 zone.fx。"),
    resource: action("更改资源余额", { id, target: recipient, add: field("number", false, { exclusiveMin: 0 }),
      consume: field("number", false, { exclusiveMin: 0 }) }, { resource: { id: "mana", add: 2 } }, "add 与 consume 必须且只能填一个，资源需已定义。"),
    status: action("叠加状态", { id, target: recipient, stacks: field("integer", false, { min: 1, max: 1024 }) },
      { status: { id: "chill", stacks: 1 } }, "状态需已定义。"),
    removeStatus: action("移除状态", { id, target: recipient }, { removeStatus: "chill" }, "状态需已定义。"),
    if: action("根据条件选择动作分支", { if: field("condition", true), then: effects, else: { ...effects, required: false } },
      { if: compare("target.health", ">", 1), then: hit }, "if、then、else 位于同一层。"),
    dash: action("沿视线水平冲刺", motion, { dash: { distance: 4, duration: "5t" } }, "使用 aim 目标。"),
    knockback: action("击退目标", motion, { knockback: 2 }, "允许直接传距离。"),
    pull: action("将目标拉向施法者", motion, { pull: 2 }, "允许直接传距离。"),
    telegraph: action("显示瞬时预警", {
      at: field("enum", true, { values: ["caster", "point"] }), shape: field("enum", true, { values: ["sector", "cylinder"] }),
      radius: { ...distance, required: true }, height: { ...distance, required: true }, angle: field("number", false, { exclusiveMin: 0, max: 360 }),
    }, { telegraph: { at: "caster", shape: "sector", radius: 8, height: 3, angle: 90 } }, "aim 扇形或 point 圆柱。"),
    projectile: action("发射投射物", {
      target: field("enum", false, { values: ["mob_players"] }),
      speed: field("number", true, { exclusiveMin: 0, max: 1280, description: "格/秒" }),
      range: { ...distance, required: true }, lifetime: { ...ticks, required: false },
      turnRate: field("number", false, { min: 0, max: 180 }), yaw: field("number", false, { min: -180, max: 180 }),
      pitch: field("number", false, { min: -90, max: 90 }), radius: field("number", false, { min: 0, max: 4 }),
      pierce: field("integer", false, { min: 0, max: 16 }), onHit: { ...effects, type: "impact[]", description: "可在碰撞点触发 at: point 的范围或区域。" },
    }, { projectile: { speed: 24, range: 16, onHit: hit } }, "偏航和俯仰偏移仅限 aim，追踪需要实体目标。"),
    area: action("选择范围内的目标", {
      ...area, effects, shape: field("enum", false, { values: [...volumes, "sector", "cone", "capsule"] }),
      angle: field("number", false, { exclusiveMin: 0, max: 360 }), length: distance,
    }, { area: { radius: 3, effects: hit } }, dimensions, "扇形还需高度和角度，圆锥和胶囊需长度和半径，定点只支持球、圆柱和盒子。"),
    zone: action("持续检测区域内的目标", {
      ...area, key: field("identifier"), fx: field("identifier"), duration: ticks, interval: ticks,
      onEnter: { ...effects, required: false }, onPulse: { ...effects, required: false },
      onExit: { ...effects, required: false }, onExpire: { ...effects, required: false },
      onResolve: field("resolution", false, { description: "结束时结算一次。人数至少 min 时按成员执行 members，支持 zone.count，否则执行同锚点和目标的范围 otherwise。" }),
    }, { zone: { key: "demo:pool", radius: 3, duration: "2s", interval: "5t", onPulse: hit } },
    dimensions, "至少提供一种事件动作。"),
    endZone: action("结束自己的命名区域", { key: id, expire: field("boolean") }, { endZone: { key: "demo:pool", expire: true } },
      "expire 为 true 时执行到期动作。"),
    delay: action("延迟后续动作", { delay: ticks }, { delay: "3t" }, "在 release 顶层使用。"),
    repeat: action("按间隔重复执行", { count: field("integer", true, { min: 1, max: 64 }),
      interval: ticks, effects: { ...effects, type: "repeatEffect[]" } },
    { repeat: { count: 3, interval: "4t", effects: hit } }, "重复体可使用即时动作、投射物、预警或 mob_players 范围。"),
    chain: action("在不同目标间弹射", { maxTargets: field("integer", true, { min: 1, max: 16 }),
      radius: { ...distance, required: true }, interval: ticks, effects },
    { chain: { maxTargets: 3, radius: 6, interval: "2t", effects: hit } }, "需要敌方实体目标。"),
    timeline: action("编排绝对时间点", { at: field("duration|mark", true, { min: 0, max: MAX_TICKS }),
      effects: { ...effects, type: "timelineEffect[]" } }, { timeline: [{ at: "4t", effects: hit }] },
    "提供 1 到 64 个时间点，按时间排序，同刻保持声明顺序。"),
    extension: action("调用外部插件动作", { id, args: field("map<formula>"), options: field("map<string>") },
      { extension: { id: "demo:mark", args: { power: 4 } } }, "ID 必须带命名空间。参数和选项合计不超过 16 个，需服务端注册。"),
    call: action("调用技能内的局部片段", fragment, { call: "strike" }, "在当前技能的 fragments 中定义。"),
    use: action("引用共享片段", fragment, { use: "demo:strike" }, "引用共享片段目录内的定义。"),
  },
};
