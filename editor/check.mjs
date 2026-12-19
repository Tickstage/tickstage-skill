import {readFileSync,writeFileSync} from 'node:fs';
import {runInNewContext, Script} from 'node:vm';
import assert from 'node:assert/strict';

const html=readFileSync(new URL('./index.html',import.meta.url),'utf8');
const scripts=[...html.matchAll(/<script[^>]*>([\s\S]*?)<\/script>/g)].map(m=>m[1]);
assert.equal(scripts.length,2);
new Script(scripts[1]);
const {sampleSkill,inspect,sample,insertFrame}=runInNewContext(scripts[0]+';({sampleSkill,inspect,sample,insertFrame})');
const doc=structuredClone(sampleSkill);
const item=inspect(doc);
const path=item.motion.path;
assert.deepEqual(sample(path,72),path[0].local);
assert.deepEqual(sample(path,18),path[1].local);
const prior=structuredClone(path);
insertFrame(path,9);
for(let t=0;t<72;t++)assert.ok(sample(path,t).every((v,i)=>Math.abs(v-sample(prior,t)[i])<1e-10));
assert.throws(()=>insertFrame(path,9));
for(const edit of [p=>p[0].tick=1,p=>p[1].tick=0,p=>p[1].local[2]=13,p=>p[1].easing='bad',p=>delete p[1].c1]){
  const bad=structuredClone(doc);edit(bad.release[0].spawn.motion.path);
  assert.throws(()=>inspect(bad));
}
if(process.argv[2])writeFileSync(process.argv[2],JSON.stringify(sampleSkill,null,2),{flag:'wx'});
console.log("EDITOR_VERIFY PASS");

// Exercise event handlers offline. This intentionally checks data flow, not browser rendering.
const noop=()=>{};
const ctx=new Proxy({createRadialGradient:()=>({addColorStop:noop})},{get:(obj,k)=>obj[k]??noop});
function element(){
  return {style:{},dataset:{},clientWidth:840,clientHeight:460,setAttribute:noop,append:noop,replaceChildren:noop,
    getContext:()=>ctx,showModal:noop,close:noop,setPointerCapture:noop,getBoundingClientRect:()=>({left:0,top:0})};
}
const elements=Object.fromEntries([...html.matchAll(/ id="([a-zA-Z]+)"/g)].map(m=>[m[1],element()]));
const env={structuredClone,document:{getElementById:id=>elements[id],createElement:element,querySelectorAll:()=>[],addEventListener:noop},
  performance:{now:()=>0},devicePixelRatio:1,Option:class{},ResizeObserver:class{observe(){}},requestAnimationFrame:noop};
const ui=runInNewContext(scripts.join('\n')+';({project,read:()=>skill,point:()=>path[index].local})',env);
elements.export.onclick();
assert.equal(JSON.parse(elements.source.value).id,doc.id);
elements.open.onclick();
elements.source.value='{"id":"noMotion"}';elements.apply.onclick();
assert.ok(elements.error.textContent);assert.equal(ui.read().id,doc.id);
const another=structuredClone(sampleSkill);another.id='test:orbit';another.release.push({heal:2});
elements.source.value=JSON.stringify(another);elements.apply.onclick();
assert.equal(ui.read().id,'test:orbit');
const original=ui.point().slice();
const [px,py]=ui.project(original);
const event=(canvas,x,y)=>({currentTarget:canvas,clientX:x,clientY:y,pointerId:1});
elements.scene.onpointerdown(event(elements.scene,px,py));
elements.scene.onpointermove(event(elements.scene,px+24,py+12));
elements.scene.onlostpointercapture();
assert.notEqual(ui.point()[0],original[0]);
elements.undo.onclick();
assert.equal(ui.point()[0],original[0]);
elements.track.onpointerdown(event(elements.track,18+804/8,15));
elements.track.onlostpointercapture();
elements.insert.onclick();
assert.equal(ui.read().release[0].spawn.motion.path[1].tick,9);
elements.tick.onchange({target:{valueAsNumber:8,min:1,max:17}});
elements.export.onclick();
const edited=JSON.parse(elements.source.value);
assert.equal(edited.release[0].spawn.motion.path[1].tick,8);
assert.equal(edited.release[1].heal,2);
console.log("EDITOR_HANDLERS PASS");
