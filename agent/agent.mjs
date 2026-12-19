#!/usr/bin/env node
// Offline CLI for trusted, local TypeScript projects. No shell or network dependency.
import {cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync} from 'node:fs';
import {dirname, join, resolve} from 'node:path';
import {fileURLToPath, pathToFileURL} from 'node:url';
import {spawnSync} from 'node:child_process';
import {analyze, diagnose, diagnosticsFor} from './diagnose.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const root = dirname(here);
const sdkDir = join(root, 'sdk/dist');
const jar = join(root, 'preview/target/skill-preview.jar');
const checker = existsSync(join(root, 'skill-check.jar')) ? join(root, 'skill-check.jar') : join(root, 'compiler/target/skill-check.jar');
const [op, ...args] = process.argv.slice(2);
let phase = 'arguments';

function run(program, argv) {
  let result = spawnSync(program, argv, {encoding:'utf8', timeout:60000, maxBuffer:32*1024*1024});
  if (result.error) throw result.error;
  if (result.signal) throw Error(program + ' terminated: ' + result.signal);
  return result;
}

function typecheck(entry) {
  const ts = importTS;
  const program = ts.createProgram([entry], {noEmit:true, strict:true, skipLibCheck:true, types:[],
    exactOptionalPropertyTypes:true, erasableSyntaxOnly:true, verbatimModuleSyntax:true,
    target:ts.ScriptTarget.ES2023, module:ts.ModuleKind.NodeNext, moduleResolution:ts.ModuleResolutionKind.NodeNext});
  return ts.getPreEmitDiagnostics(program).map(d => {
    const p = d.file?.getLineAndCharacterOfPosition(d.start ?? 0);
    return {file:d.file?.fileName,line:p && p.line+1,column:p && p.character+1,code:'TS'+d.code,
      message:ts.flattenDiagnosticMessageText(d.messageText,'\n')};
  });
}

function ensureNew(path) {
  if (existsSync(path)) throw Error('Output already exists: ' + path);
}

function checkPacks(root, multi = true) {
  phase='compiler';
  const result=run('java',['-jar',checker,multi?'--packs':'--pack',root]);
  if (result.status===0) return {ok:true,phase};
  const errors=(result.stderr || result.stdout).replaceAll(root+'/','');
  return {ok:false,phase,diagnostics:diagnosticsFor([errors])};
}

function scenario(pack, file, chase = false) {
  phase = chase ? 'chase' : 'scenario';
  const r = run('java',['-jar',jar,'--pack',pack,chase?'--chase':'--scenario',file]);
  let report;
  try { report = JSON.parse(r.stdout); }
  catch { throw Error(r.stderr || r.stdout || 'Missing scenario report'); }
  return analyze({ ...report, phase, ok:r.status === 0 && report.ok === true });
}

let importTS;
async function main() {
  if (!op || op === 'help') return {ok:true,commands:['init NEW_DIR [PACK_ID]','check-packs ROOT','mechanisms [NAME]',
    'check PROJECT','build PROJECT NEW_PACK','verify PROJECT NEW_PACK','scenario PACK FILE.json','chase PACK GROUP NEW.json','preview PACK SKILL NEW.html','replay PACK SCENARIO.json NEW.html']};
  if ((op === 'preview' || op === 'replay') && args.length === 3) {
    phase=op;
    const output=resolve(args[2]);
    ensureNew(output);
    const subject=op==='preview'?['--skill',args[1]]:['--scenario',resolve(args[1])];
    const result=run('java',['-jar',jar,'--pack',resolve(args[0]),...subject,'--format','html']);
    if (!/<html[ >]/i.test(result.stdout) || (result.status!==0 && !(op==='replay' && result.status===1)))
      throw Error(result.stderr || result.stdout.slice(0,1000) || 'Preview failed');
    writeFileSync(output,result.stdout,{flag:'wx'});
    return {ok:result.status===0,phase,output};
  }
  if (op === 'chase' && args.length === 3) {
    const output=resolve(args[2]);
    ensureNew(output);
    const {script,...report}=scenario(resolve(args[0]),args[1],true);
    if (script) {
      // Map.of has no stable iteration order across JVMs. Preserve array order and sort mapping keys.
      const canonical=(_,value)=>value && typeof value==='object' && !Array.isArray(value)
        ? Object.fromEntries(Object.entries(value).sort(([a],[b])=>a<b?-1:a>b?1:0)) : value;
      writeFileSync(output,JSON.stringify(script,canonical,2)+'\n',{flag:'wx'});
      report.output=output;
    }
    return report;
  }
  if (op === 'scenario' && args.length === 2) return scenario(...args.map(x=>resolve(x)));
  if (op === 'mechanisms' && args.length <= 1) {
    phase = 'catalog';
    const {mechanismCatalog:cat} = await import(pathToFileURL(join(sdkDir,'index.js')));
    const name=args[0];
    if (name && !Object.hasOwn(cat.actions,name)) throw Error('Unknown action: '+name);
    return {ok:true,version:cat.version,...(name?{name,...cat.actions[name]}:{actions:cat.actions})};
  }
  if (op === 'check-packs' && args.length === 1) return checkPacks(resolve(args[0]));
  if (op === 'init' && (args.length === 1 || args.length === 2)) {
    phase = 'init';
    const dir = resolve(args[0]), id = args[1];
    if (id !== undefined) {
      const {packId}=await import(pathToFileURL(join(sdkDir,'packs.js')));
      packId(id);
    }
    mkdirSync(dir);
    cpSync(sdkDir,join(dir,'sdk'),{recursive:true,filter:f=>f===sdkDir || /\.(js|d\.ts)$/.test(f)});
    writeFileSync(join(dir,'package.json'),'{"type":"module","private":true}\n');
    for (const f of ['skill.mts','scenario.json']) {
      let text=readFileSync(join(here,f),'utf8');
      if (id !== undefined) {
        text=text.replaceAll('demo:bolt',id+':bolt');
        if (f==='skill.mts') text=text.replaceAll('SkillPack','NamedSkillPack')
          .replace('export default {','export default {\n  id: '+JSON.stringify(id)+',');
      }
      writeFileSync(join(dir,f),text,{flag:'wx'});
    }
    return {ok:true,project:dir,entry:join(dir,'skill.mts')};
  }
  // Invoked only by our parent process so a user's console.log cannot corrupt the JSON response.
  if (op === '_emit' && args.length === 2 && process.env.TICKSTAGE_EMIT === '1') {
    const {compilePack,compilePacks}=await import(pathToFileURL(join(sdkDir,'index.js')));
    const source = await import(pathToFileURL(args[0]));
    const pack = source.default;
    const files = Array.isArray(pack) ? compilePacks(pack)
      : Object.hasOwn(pack,'id') ? compilePacks([pack]) : compilePack(pack);
    for (const [path,contents] of Object.entries(files)) {
      const file = join(args[1],path);
      mkdirSync(dirname(file),{recursive:true});
      writeFileSync(file,contents,{flag:'wx'});
    }
    return {ok:true};
  }
  if (!['check','build','verify'].includes(op) || args.length !== (op==='check'?1:2)) throw Error('Run node agent/agent.mjs help');
  const project=resolve(args[0]), entry=join(project,'skill.mts');
  const output=args[1] && resolve(args[1]);
  if (output) ensureNew(output);
  phase='typescript';
  importTS=(await import(pathToFileURL(join(root,'sdk/node_modules/typescript/lib/typescript.js')))).default;
  const diagnostics=typecheck(entry);
  if (diagnostics.length) return {ok:false,phase,diagnostics};
  const tmp=mkdtempSync(join(output?dirname(output):project,'.skill-'));
  const pack=join(tmp,'pack');
  try {
    phase='sdk';
    const worker=spawnSync(process.execPath,[fileURLToPath(import.meta.url),'_emit',entry,pack],
      {encoding:'utf8',timeout:30000,env:{...process.env,TICKSTAGE_EMIT:'1'}});
    if (worker.error) throw worker.error;
    if (worker.status!==0) return {ok:false,phase,diagnostics:[{message:worker.stderr || worker.stdout || 'Skill module aborted'}]};
    const folder=join(pack,'packs');
    const multi=existsSync(folder);
    const checked=checkPacks(pack,multi);
    if (!checked.ok) return checked;
    let report;
    if (op==='verify') {
      let subject=pack;
      if (multi) {
        const members=readdirSync(folder);
        if (members.length!==1) throw Error('verify accepts one pack; use check or build for a pack set');
        subject=join(folder,members[0]);
      }
      report=scenario(subject,join(project,'scenario.json'));
      if (!report.ok) return report;
    }
    if (output) {
      phase='export';
      ensureNew(output);
      renameSync(pack,output);
    }
    return {ok:true,phase:output?'export':'compiler',output,report};
  } finally { rmSync(tmp,{recursive:true,force:true}); }
}

try {
  const result=await main();
  if (!result.ok) process.exitCode=1;
  process.stdout.write(JSON.stringify(result)+'\n');
} catch (error) {
  const worker=op==='_emit';
  const message=worker ? error.stack : error.message;
  if (worker) process.stderr.write(message+'\n');
  else process.stdout.write(JSON.stringify({ok:false,phase,diagnostics:[diagnose(message)]})+'\n');
  process.exitCode=2;
}
