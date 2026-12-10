"""Offline validation of the exact Minecraft-expanded raster shaders; never launches the game."""
from pathlib import Path
import re, zipfile, subprocess, os, json
root=Path(__file__).resolve().parent.parent
mc=Path(os.environ.get("CAUSTICA_MC_JAR",str(Path.home()/".gradle/caches/fabric-loom/26.2/minecraft-merged.jar")))
sdk=Path(os.environ.get("VULKAN_SDK","C:/VulkanSDK/1.4.357.0"))/"Bin"
out=root/"build/litematica-compat/shader-validation"
out.mkdir(parents=True,exist_ok=True)
with zipfile.ZipFile(mc) as jar:
 def expand(text,seen):
  def include(m):
   ident=m.group(1);namespace,sep,name=ident.partition(":")
   if not sep: namespace,name="minecraft",namespace
   key=f"assets/{namespace}/shaders/include/{name}"
   if key in seen:return ""
   seen.add(key)
   return expand(jar.read(key).decode(),seen)
  text=re.sub(r"#moj_import\s+<([^>]+)>",include,text)
  return re.sub(r"^\s*#version[^\n]*", "",text,flags=re.M)
 checks=[]
 for stage,ext in [("vert","vsh"),("frag","fsh")]:
  original=(root/f"src/main/resources/assets/caustica/shaders/litematica_pbr.{ext}").read_text()
  text=expand(original,set())
  for cutout in ([None,"0.1"] if stage=="frag" else [None]):
   name=stage+("-cutout" if cutout else "")
   source=out/(name+"."+stage)
   source.write_text("#version 450\n"+(f"#define ALPHA_CUTOUT {cutout}\n" if cutout else "")+text)
   spv=out/(name+".spv")
   subprocess.run([str(sdk/"glslangValidator.exe"),"-V","--target-env","vulkan1.2","--auto-map-bindings","--auto-map-locations","-S",stage,str(source),"-o",str(spv)],check=True)
   subprocess.run([str(sdk/"spirv-val.exe"),"--target-env","vulkan1.2",str(spv)],check=True)
   checks.append(name)
 for fragment in ["frag", "frag-cutout"]:
  subprocess.run([str(sdk/"glslangValidator.exe"),"-V","--target-env","vulkan1.2","--auto-map-bindings","--auto-map-locations","-l",str(out/"vert.vert"),str(out/(fragment+".frag")),"-o",str(out/(fragment+"-linked.spv"))],check=True)
 (out/"result.json").write_text(json.dumps({"validated":checks,"runtimeTested":False},indent=2))
 print("Validated Litematica raster variants:",", ".join(checks))
