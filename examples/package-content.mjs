// Convert previously verified example folders into non-overlapping installation archives.
import { readFileSync, writeFileSync, mkdirSync, cpSync, readdirSync, rmSync } from "node:fs";
import { join } from "node:path";
const [stage, samples] = process.argv.slice(2);
const root = (name) => join(stage, name, "plugins/TickstageSkill");
const json = (path, value) => writeFileSync(path, JSON.stringify(value, null, 2) + "\n");
const read = path => JSON.parse(readFileSync(path, "utf8"));
function install(name, id, map, namespaces = [id]) {
  const source = root("check-" + name);
  const dir = root(name);
  // This path is in the new isolated build folder. Never modify server data.
  rmSync(dir, {recursive:true});
  const dest = join(dir, "packs", id);
  mkdirSync(dest,{recursive:true});
  for(const file of readdirSync(source)) {
    if(file !== "config.yml") cpSync(join(source,file),join(dest,file),{recursive:true});
  }
  json(join(dest,"pack.yml"), {id,namespaces});
  const file = join(dest,"bindings.yml");
  json(file,read(file).map(binding=>({...binding,material:map[binding.material] ?? binding.material})));
  if(["Gallery","Swords"].includes(name)){
    const content=readFileSync(join(samples,name+".yml"),"utf8");
    const start=content.indexOf("  groups:");
    if(start<0) throw Error("Missing display groups");
    const displays = content.slice(start).replace(/^  /gm,"");
    if (name === "Gallery") {
      const split = displays.indexOf('  - group: "studio:stars"');
      if (split < 0) throw Error("Missing editor display");
      const studio = join(dir, "packs", "studio");
      mkdirSync(join(studio,"skills"), { recursive:true });
      cpSync(join(stage,"studio-example.yml"), join(studio,"skills/studio~aurora.yml"));
      json(join(studio,"pack.yml"),{id:"studio"});
      writeFileSync(join(studio,"displays.yml"),"groups:\n"+displays.slice(split));
      writeFileSync(join(dest,"displays.yml"), displays.slice(0,split));
    } else writeFileSync(join(dest,"displays.yml"),displays);
  }
}
install("Storm","storm",{BLAZE_ROD:"COPPER_INGOT"});
install("Emberblade","emberblade",{IRON_SWORD:"GOLDEN_SWORD",BLAZE_ROD:"MAGMA_CREAM"});
install("Swords","blades",{IRON_SWORD:"DIAMOND_SWORD",BLAZE_ROD:"ECHO_SHARD"});
install("Gallery","gallery",{BLAZE_ROD:"FIRE_CHARGE"},["gallery","astral"]);
// Play deliberately exercises the classic directory layout. It must not replace host settings.
rmSync(join(root("Play"),"config.yml"));
