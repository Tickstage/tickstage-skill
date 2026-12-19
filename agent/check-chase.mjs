// Run against a fresh copy of the packaged CLI and the shipped Swords pack.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {cpSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {fileURLToPath} from 'node:url';

const work=mkdtempSync(join(tmpdir(),'tickstage-chase-'));
const cli=fileURLToPath(new URL('./agent.mjs',import.meta.url));
function run(ok,...args) {
  const proc=spawnSync(process.execPath,[cli,...args],{encoding:'utf8',timeout:30000,maxBuffer:33554432});
  if (proc.error) throw proc.error;
  const result=JSON.parse(proc.stdout);
  assert.equal(result.ok,ok,proc.stdout.slice(0,1000));
  assert.equal(proc.status===0,ok);
  return result;
}
try {
  const pack=join(work,'test pack');
  cpSync(process.argv[2],pack,{recursive:true});
  const output=join(work,'chase.json');
  const chase=file=>['chase',pack,'blades:swords',file];
  const first=run(true,...chase(output));
  assert.equal(first.summary.contacts,12);
  assert.equal(first.summary.damaged,12);
  assert.equal(first.summary.arrived,12);
  assert.equal(first.summary.healthLost,48);
  assert.equal(first.summary.trajectories.length,12);
  assert.ok(first.summary.trajectories.every(t=>t.distance>0 && t.firstContactTick>0));
  assert.deepEqual(run(true,'scenario',pack,output).summary,first.summary);
  const original=readFileSync(output,'utf8');
  run(false,...chase(output));
  assert.equal(readFileSync(output,'utf8'),original);
  const second=join(work,'again.json');
  run(true,...chase(second));
  assert.equal(readFileSync(second,'utf8'),original);
  const blocked=JSON.parse(original);
  const shot=blocked.steps.find(s=>s.cast?.target==='dummy');
  blocked.steps.splice(blocked.steps.indexOf(shot)+1,0,{tick:shot.tick,obstacle:{min:[6,-5,-10],max:[7,5,10]}});
  writeFileSync(second,JSON.stringify(blocked));
  const failed=run(false,'scenario',pack,second);
  assert.equal(failed.summary.blocked,12);
  assert.equal(failed.summary.contacts,0);
  assert.equal(failed.summary.trajectories[0].firstBlock.position.length,3);
  assert.ok(failed.diagnostics.some(d=>d.field==='blades:swords.contacts' && d.hint.includes('BLOCKED')));
  const missing=join(work,'invalid.json');
  const invalid=run(false,'chase',pack,'missing:group',missing);
  assert.ok(invalid.errors[0].includes('spawn.group'));
  const file=join(pack,'skills','blades~summon_swords.yml');
  const input=JSON.parse(readFileSync(file,'utf8'));
  const spawn=input.release.find(step=>step.spawn).spawn;
  spawn.onDamage=[{resource:{id:'missing_pool',target:'caster',consume:1}}];
  writeFileSync(file,JSON.stringify(input));
  const absent=run(false,...chase(missing));
  assert.ok(absent.diagnostics.some(d=>d.hint?.includes('resources.yml')));
  assert.equal(existsSync(missing),false);
  delete spawn.onDamage;
  spawn.motion.speed=0;
  const bad=JSON.stringify(input,null,2);
  writeFileSync(file,bad);
  const broken=run(false,...chase(missing));
  assert.ok(broken.diagnostics.some(d=>d.file?.endsWith('summon_swords.yml') && d.line>0 && d.hint?.includes('motion.speed')));
  assert.equal(readFileSync(file,'utf8'),bad);
  assert.equal(existsSync(missing),false);
  console.log('CHASE_VERIFY PASS generation replay positions diagnostics no-overwrite');
} finally { rmSync(work,{recursive:true,force:true}); }
