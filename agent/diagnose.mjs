// All suggestions are advisory. Keep the original compiler message and coordinates.
const hints = [
  [/未定义的资源|unknown resource/i, '检查包根目录的 resources.yml 是否声明了该资源，核对技能中的资源 ID。离线检查不会自动使用服务器运行时创建的资源文件。'],
  [/\.motion\.speed\b|speed must/i, '按编译器给出的范围设置 motion.speed，例如每刻 0.8 格。'],
  [/\.motion\.stages|stage tick|overlap|previous transition/i, '先声明 motion.formation，每段 tick 至少为前段 tick 与 duration 之和。'],
  [/\.motion\.formation|spacing|rowHeight/i, '检查 formation 的必填字段和间距范围，可用 node agent/agent.mjs mechanisms spawn 查看。'],
  [/\.motion\.path|keyframe/i, '检查 path 的帧数和 local 三元数组，首帧 tick 为 0，后续严格递增。'],
  [/maxTargets/i, '按编译器给出的范围设置 spawn.maxTargets，使用多目标时需提供 motion。'],
  [/onDamage|var\.object\./i, '检查 spawn.onDamage 内的条件与动作。仅在对象确认扣血后读写 var.object，禁止递归伤害。'],
  [/unknown skill/i, '检查引用的技能 ID 和命名空间，并先修复该技能文件内的编译错误。'],
  [/unknown (?:field|key)|unexpected (?:field|key)/i, '核对字段拼写和层级。对象字段可用 node agent/agent.mjs mechanisms spawn 查看。'],
];

export function diagnose(message) {
  const where = message.match(/^(.+?\.yml):(\d+):(\d+) (.*)$/);
  // The compiler may wrap a leaf diagnostic in its parent's mapping location.
  if (where) {
    const inner = message.lastIndexOf(where[1]+':');
    const leaf = inner > 0 && message.slice(inner+where[1].length).match(/^:(\d+):(\d+) /);
    if (leaf) { where[2]=leaf[1]; where[3]=leaf[2]; }
  }
  const hint = hints.find(([pattern]) => pattern.test(message))?.[1];
  return { ...(where ? {file:where[1],line:+where[2],column:+where[3]} : {}), message, ...(hint ? {hint} : {}) };
}

// Keep the original report intact. A parser and a validating pass may emit
// the same line, but separate source locations or assertion ticks are distinct.
export function diagnosticsFor(messages) {
  const lines = messages.flatMap(message => message.split(/\r?\n/)).filter(line => line.trim());
  return Array.from(new Set(lines), diagnose);
}

function advice(check) {
  const {field,actual} = check;
  if (field.startsWith('cast.')) {
    if (['BUSY','RECOVERING','COOLDOWN'].includes(actual)) return '推迟指令，等前一技能的前摇、蓄力、时间轴和冷却结束。';
    if (actual==='NO_OBJECT') return '确认召唤成功，检查 group、verb 和对象到期刻。';
    if (actual==='INVALID_TARGET') return '检查敌我队伍与距离，目标应同时处于技能范围和 motion.range 内。';
    if (actual==='INSUFFICIENT_RESOURCE') return '核对 resources.yml 中的初始余额与各技能 cost。';
    return '检查该刻的施法结果和技能前置条件。';
  }
  if (field.includes('.objectValues.')) return '按对象编号核对确认扣血记录和 spawn.onDamage 中的写入与重置条件。';
  if (field.endsWith('.minSpacing')) return '核对阵型列数、spacing 和 rowHeight，确保断言在展开完成后执行。';
  if (field.endsWith('.maxAngle')) return '检查指向的目标，给 aimTicks 与 turn 足够的转向时间。';
  if (field.endsWith('.contacts')) return '检查 BLOCKED 和 EXPIRED 事件，核对 motion.range、speed、stagger 和 lifetime。';
  if (field.endsWith('.damaged')) return '对照接触数、motion.damage 和目标生命，接触不保证产生有效伤害。';
  return '核对断言时间、预期值和前序事件。';
}

export function analyze(report) {
  const paths = new Map();
  const targets = new Map();
  let healthLost = 0, contacts = 0, damaged = 0, blocked = 0, arrived = 0;
  for (const e of report.events) {
    if (e.type === 'hit') {
      healthLost += e.damage;
      targets.set(e.target, (targets.get(e.target) ?? 0) + 1);
    }
    if (e.type !== 'object') continue;
    if (e.kind === 'SPAWNED') {
      paths.set(e.id,{id:e.id,actor:e.actor,group:e.group,castId:e.castId,spawnTick:e.tick,
        distance:e.travel,contacts:0,damaged:0,blocked:0,arrived:0});
    }
    const item = paths.get(e.id);
    if (!item) continue;
    switch (e.kind) {
      case 'HIT': contacts++; item.contacts++; item.firstContactTick ??= e.tick; break;
      case 'DAMAGED': damaged++; item.damaged++; break;
      case 'BLOCKED': blocked++; item.blocked++; item.firstBlock ??= {tick:e.tick,position:e.position}; break;
      case 'ARRIVED': arrived++; item.arrived++; break;
      case 'EXPIRED': case 'DISSOLVED': item.terminal=e.kind; item.endTick=e.tick; break;
    }
  }
  const diagnostics = diagnosticsFor(report.errors);
  for (const c of report.checks) if (!c.ok) diagnostics.push({...c,hint:advice(c)});
  const summary = {objects:paths.size,contacts,damaged,blocked,arrived,healthLost,
    hitsByTarget:Object.fromEntries(targets),trajectories:[...paths.values()]};
  return {...report,summary,diagnostics};
}
