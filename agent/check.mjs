import {spawnSync} from 'node:child_process';
import {existsSync, readFileSync, writeFileSync, mkdtempSync, rmSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import assert from 'node:assert/strict';

import {diagnosticsFor, analyze} from './diagnose.mjs';

const leaf='skills/a.yml:9:4 $.motion.speed invalid';
const wrapped='skills/a.yml:2:2 '+leaf;
const errors=[wrapped+'\r\n'+wrapped+'\n',leaf];
const diagnostic=diagnosticsFor(errors);
assert.deepEqual(diagnostic.map(d=>d.message),[wrapped,leaf]);
assert.equal(diagnostic[0].line,9);
assert.equal(diagnostic[0].column,4);
assert.ok(diagnostic[0].hint.includes('motion.speed'));
const checks=[1,2].map(tick=>({tick,ok:false,field:'probe.contacts'}));
const report=analyze({events:[],checks,errors});
assert.deepEqual(report.errors,errors);
assert.deepEqual(report.diagnostics.slice(0,2),diagnostic);
assert.deepEqual(report.diagnostics.slice(2).map(d=>d.tick),[1,2]);

const work = mkdtempSync(join(tmpdir(), 'tickstage-agent-'));
const project = join(work,'first skill');
const pack = join(work,'validated');
function run(success,...args) {
  const p = spawnSync(process.execPath, ['agent/agent.mjs', ...args], {encoding:'utf8',timeout:90000,maxBuffer:33554432});
  if (p.error) throw p.error;
  const data = JSON.parse(p.stdout);
  assert.equal(data.ok, success, p.stdout.slice(0,1500)+p.stderr);
  assert.equal(p.status===0,success);
  console.log(args[0],data.phase??'ok',data.diagnostics?.[0]?.code??'',data.report?.checks?.length??'');
  return data;
}
try {
  const info=run(true,'mechanisms','spawn');
  assert.ok(info.fields.count);
  run(false,'mechanisms','notAnAction');
  run(true,'init',project);
  run(false,'init',project);
  const entry = join(project,'skill.mts');
  const original=readFileSync(entry,'utf8');
  writeFileSync(entry,original.replace('damage(6)','damage(false)'));
  const invalid=run(false,'verify',project,pack);
  assert.equal(invalid.phase,'typescript');
  assert.ok(invalid.diagnostics.some(d=>d.file===entry && d.line>0 && d.column>0));
  assert.ok(!existsSync(pack));
  writeFileSync(entry,original.replace('damage(6)','damage(4)'));
  const wrong=run(false,'verify',project,pack);
  assert.equal(wrong.phase,'scenario');
  assert.ok(wrong.checks.some(c=>!c.ok && c.actual===92 && c.expected===88));
  assert.ok(!existsSync(pack));
  writeFileSync(entry,original);
  const result=run(true,'verify',project,pack);
  assert.ok(result.report.checks.length>=5);
  assert.ok(existsSync(join(pack,'skills/demo~bolt.yml')));
  run(false,'verify',project,pack);
  run(true,'scenario',pack,join(project,'scenario.json'));
  const html=join(work,'demo.html');
  run(true,'preview',pack,'demo:bolt',html);
  assert.ok(readFileSync(html,'utf8').includes('<html'));
} finally { rmSync(work,{recursive:true,force:true}); }
