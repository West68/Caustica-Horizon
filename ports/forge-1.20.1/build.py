# Offline build for Forge 1.20.1 (Java 17): the external Vulkan preview and the first part of the full renderer.
# The source is that of NeoForge 1.21.1 (see ../neoforge-1.21.1), converted once more by ../legacy/forge1201.py,
# plus this folder's src. ../legacy/srg.py translates between Mojang's names and the ones Forge runs with.
# Resources come from the finished 26.2 build, so build that first. Downloads nothing.
import hashlib, importlib.util, json, os, pathlib, re, shutil, subprocess, sys, zipfile

sys.stdout.reconfigure(encoding="utf-8")

def setting(name, what):
    """A path on this machine, from an environment variable (nothing machine-specific in the repository)."""
    value = os.environ.get(name)
    if not value:
        sys.exit(f"set {name}: {what}")
    return pathlib.Path(value)

ROOT = pathlib.Path(__file__).resolve().parent
PROJECT = ROOT.parents[1]
LEGACY = ROOT.parent / "legacy"
NEO_SRC = ROOT.parent / "neoforge-1.21.1/src"
MAIN = PROJECT / "versions/26.2/build"
PACKAGE = "dev/comfyfluffy/caustica"
MC = setting("CAUSTICA_MC_DIR", "the .minecraft folder with Forge 1.20.1-47.4.23 installed")
LIB = MC / "libraries"
INSTANCE = setting("CAUSTICA_FORGE_INSTANCE", "the version json of a Forge 1.20.1 instance (its library list)")
SR = setting("CAUSTICA_SR_JAR", "a Super Resolution 1.20.1 jar (for its LWJGL VMA copy)")
JDK = setting("CAUSTICA_JDK17", "the bin folder of a Java 17 JDK")
FORGE, MCP = "1.20.1-47.4.23", "1.20.1-20230612.114412"
LWJGL_VMA_SHA1 = "ac9dd9738fee486984a965fd7a6f8fe0a6be36f2"  # the copy in the SR jar (Windows and Linux in one jar)
LWJGL_VULKAN_SHA1 = "e35906651a321f80f8b140fde29e35bd0d794601"  # org.lwjgl:lwjgl-vulkan:3.3.4 on Maven Central
LOW_PRIORITY = 0x00004000
VERSION = re.search(r"^mod_version=(.+)$", (PROJECT / "gradle.properties").read_text(encoding="utf-8"), re.M).group(1).strip()
PORT_VERSION = VERSION + os.environ.get("CAUSTICA_PORT_PATCH", "")  # e.g. ".1": a fix of this port only


def load(name):
    spec = importlib.util.spec_from_file_location(name, LEGACY / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


transform, forge1201, srg = load("transform"), load("forge1201"), load("srg")
work, out, cache = ROOT / "work", ROOT / "out", ROOT / "work-names"
shutil.rmtree(work, ignore_errors=True)
(work / "classes").mkdir(parents=True)
out.mkdir(exist_ok=True)
cache.mkdir(exist_ok=True)

records = sorted((MAIN / "generated/sources/shaderRecords").rglob("*.java"))
release = MAIN / f"release/Caustica-Horizon-26.2-fabric-{VERSION}.jar"
assert records and release.exists(), "build 26.2 first"
newest_source = max(f.stat().st_mtime for d in ("src/main", "shaders") for f in (PROJECT / d).rglob("*")
                    # only shaders, natives and assets are taken from that jar; the extvk classes are compiled here
                    if f.is_file() and not (f.suffix == ".java" and f.parent.name == "extvk"))
assert release.stat().st_mtime > newest_source, "the 26.2 build is older than the source; build it first"

# The game and Forge with readable names; made once, as it takes a while.
names = srg.Names(LIB, MCP)
names.write(work / "to-mojang.tsrg", False)
names.write(work / "to-srg.tsrg", True)
runtime = {"forge-client": LIB / f"net/minecraftforge/forge/{FORGE}/forge-{FORGE}-client.jar",
           "forge-universal": LIB / f"net/minecraftforge/forge/{FORGE}/forge-{FORGE}-universal.jar",
           "game": LIB / f"net/minecraft/client/{MCP}/client-{MCP}-srg.jar"}
readable = []
for name, jar in runtime.items():
    stamp = hashlib.sha256(jar.read_bytes() + (work / "to-mojang.tsrg").read_bytes()).hexdigest()[:12]
    target = cache / f"{name}-{stamp}.jar"
    if not target.exists():
        print("renaming", jar.name)
        part = cache / f"{name}-{stamp}.part.jar"
        part.unlink(missing_ok=True)
        srg.rename(JDK / "java.exe", LIB, jar, part, work / "to-mojang.tsrg", [j for j in runtime.values() if j != jar])
        part.rename(target)
    readable.append(target)

# Source: converted main tree, shared classes, 1.21.1 classes, then this folder's own.
converted = work / "converted"
transform.run(PROJECT, converted)
# The settings pages of 26.2 (built on OptionInstance, which 1.20.1 has too); only this port shows them.
for extra in ("client/RtVideoOptions.java",):
    raw = (PROJECT / "src/main/java" / PACKAGE / extra).read_text(encoding="utf-8").replace(chr(13), "")
    (converted / PACKAGE / extra).parent.mkdir(parents=True, exist_ok=True)
    text = transform.rename(raw)
    if extra.endswith("RtVideoOptions.java"):
        # 26.2's frame generation option drives Streamline; here it is the external presenter's setting.
        start = text.index("    private static OptionInstance<Integer> frameGeneration() {")
        end = text.index("    private static OptionInstance<String> exposureMode()")
        text = (text[:start] + "    private static OptionInstance<Integer> frameGeneration() {" + chr(10)
                + "        return dev.comfyfluffy.caustica.forge.ExtVkOptions.frameGeneration();" + chr(10)
                + "    }" + chr(10) + chr(10) + text[end:])
    (converted / PACKAGE / extra).write_text(text, encoding="utf-8", newline=chr(10))
inputs = [(converted, f) for f in sorted(converted.rglob("*.java"))]
inputs += [(LEGACY / "src", f) for f in sorted((LEGACY / "src").rglob("*.java"))]
inputs += [(NEO_SRC, f) for f in sorted(NEO_SRC.rglob("*.java"))
           if f.relative_to(NEO_SRC / PACKAGE).as_posix() not in forge1201.REPLACED]
own = [(ROOT / "src", f) for f in sorted((ROOT / "src").rglob("*.java"))]
sources, done, seen = list(records), set(), set()
for base, f in inputs + own:
    name = f.relative_to(base / PACKAGE).as_posix()
    text = f.read_text(encoding="utf-8")
    if name not in ("legacy/VertexOutput.java", "legacy/Java17.java", "mixin/ParticleGlSkipMixin.java", "mixin/GlTerrainSkipMixin.java", "mixin/DhGlTerrainSkipMixin.java",
                    "mixin/AnimUploadMixin.java", "mixin/AnimTickMixin.java",
                    "mixin/PhysicsModUploadMixin.java", "mixin/PhysicsModRenderMixin.java"):  # game types as they are
        text = forge1201.convert(name, text, names, transform.Port, done)
    if name.startswith("neoforge/"):
        name = "forge/" + name[len("neoforge/"):]
    assert name not in seen, "a class exists twice: " + name
    seen.add(name)
    target = work / "src" / PACKAGE / name
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(text, encoding="utf-8", newline="\n")
    sources.append(target)
assert done == set(forge1201.EDITS), f"edits without a file: {set(forge1201.EDITS) - done}"
print("second conversion:", len(seen), "files,", len(done), "with exact edits")

with zipfile.ZipFile(SR) as z:
    vulkan = z.read("META-INF/jarjar/lwjgl-vulkan-3.3.4.jar")
assert hashlib.sha1(vulkan).hexdigest() == LWJGL_VULKAN_SHA1, "not the official LWJGL jar"
(work / "lwjgl-vulkan-3.3.4.jar").write_bytes(vulkan)
with zipfile.ZipFile(SR) as z:
    vma = z.read("META-INF/jarjar/lwjgl-vma-3.3.4-merged.jar")
assert hashlib.sha1(vma).hexdigest() == LWJGL_VMA_SHA1, "the VMA library has changed"
(work / "lwjgl-vma-3.3.4.jar").write_bytes(vma)

cp = readable + [work / "lwjgl-vulkan-3.3.4.jar", work / "lwjgl-vma-3.3.4.jar"]
for l in json.loads(INSTANCE.read_text(encoding="utf-8-sig"))["libraries"]:
    a = l.get("downloads", {}).get("artifact", {}).get("path")
    if a and "natives-" not in a and (LIB / a).exists():
        cp.append(LIB / a)
for m in ("fmlcore", "javafmllanguage", "fmlloader"):
    cp.append(LIB / f"net/minecraftforge/{m}/{FORGE}/{m}-{FORGE}.jar")
missing = [str(p) for p in cp if not p.exists()]
assert not missing, missing


def run(*cmd):
    r = subprocess.run([str(c) for c in cmd], capture_output=True, text=True, encoding="utf-8", errors="replace", creationflags=LOW_PRIORITY)
    text = (r.stdout + r.stderr).strip()
    if text:
        print(text[-6000:])
    if r.returncode:
        sys.exit(f"{pathlib.Path(str(cmd[0])).name} failed: {r.returncode}")


quote = lambda p: '"' + pathlib.Path(p).as_posix() + '"'
args = work / "javac.args"
args.write_text("\n".join(["--release 17", "-encoding UTF-8", "-proc:none", "-g", "-Xmaxerrs 20000", "-d " + quote(work / "classes"),
                           '-cp "' + ";".join(p.as_posix() for p in cp) + '"'] + [quote(s) for s in sources]), encoding="utf-8")
run(JDK / "javac.exe", "-J-Dfile.encoding=UTF-8", "-J-Duser.language=en", "@" + str(args))

# Back to the names Forge runs with. The game itself is needed to find overridden and inherited members.
with zipfile.ZipFile(work / "readable.jar", "w") as z:
    for f in sorted((work / "classes").rglob("*.class")):
        z.write(f, f.relative_to(work / "classes").as_posix())
srg.rename(JDK / "java.exe", LIB, work / "readable.jar", work / "renamed.jar", work / "to-srg.tsrg", readable)

sdk = os.environ.get("VULKAN_SDK")
tool = lambda n: pathlib.Path(sdk) / "Bin" / (n + ".exe") if sdk else n
spv = work / "extvk_world.comp.spv"
run(tool("glslangValidator"), "-V", "--target-env", "vulkan1.2", PROJECT / "shaders/extvk/extvk_world.comp", "-o", spv)
run(tool("spirv-val"), "--target-env", "vulkan1.2", spv)
hdr_spv = work / "extvk_hdr.comp.spv"  # HDR10 output of the Vulkan presenter (extvk/ExtVkHdr)
run(tool("glslangValidator"), "-V", "--target-env", "vulkan1.2", PROJECT / "shaders/extvk/extvk_hdr.comp", "-o", hdr_spv)
run(tool("spirv-val"), "--target-env", "vulkan1.2", hdr_spv)

toml = f'''modLoader = "javafml"
loaderVersion = "[47,)"
license = "LGPL-3.0-or-later"

[[mods]]
modId = "caustica"
version = "{PORT_VERSION}"
displayName = "Caustica Horizon"
authors = "ComfyFluffy, Ruiwen68"
description = \'\'\'
Caustica Horizon external Vulkan test version: hardware ray tracing next to the game's OpenGL renderer.
Off by default, see config/caustica-extvk.properties.
\'\'\'

[[dependencies.caustica]]
modId = "minecraft"
mandatory = true
versionRange = "[1.20.1]"
ordering = "NONE"
side = "CLIENT"

[[dependencies.caustica]]
modId = "super_resolution"
mandatory = false
versionRange = "*"
ordering = "AFTER"
side = "CLIENT"
'''
jarjar = {"jars": [{"identifier": {"group": "org.lwjgl", "artifact": "lwjgl-vulkan"},
                    "version": {"range": "[3.3.4,)", "artifactVersion": "3.3.4"},
                    "path": "META-INF/jarjar/lwjgl-vulkan-3.3.4.jar", "isObfuscated": False},
                   {"identifier": {"group": "org.lwjgl", "artifact": "lwjgl-vma"},
                    "version": {"range": "[3.3.4,)", "artifactVersion": "3.3.4"},
                    "path": "META-INF/jarjar/lwjgl-vma-3.3.4.jar", "isObfuscated": False}]}
notice = (ROOT.parent / "LICENSE-LWJGL.txt").read_text(encoding="utf-8")
jar = out / f"Caustica-Horizon-1.20.1-forge-{PORT_VERSION}.jar"
with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nAutomatic-Module-Name: caustica\r\nMixinConfigs: caustica.mixins.json\r\n\r\n")
    z.writestr("META-INF/mods.toml", toml)
    z.writestr("META-INF/jarjar/metadata.json", json.dumps(jarjar, indent=2))
    z.writestr(zipfile.ZipInfo("META-INF/jarjar/lwjgl-vulkan-3.3.4.jar"), vulkan)  # stored, like other nested jars
    z.writestr("META-INF/LICENSE-LWJGL.txt", notice)
    z.writestr("pack.mcmeta", json.dumps({"pack": {"description": "Caustica Horizon", "pack_format": 15}}))
    z.writestr(zipfile.ZipInfo("META-INF/jarjar/lwjgl-vma-3.3.4.jar"), vma)
    mixins = json.loads((ROOT.parent / "neoforge-1.21.1/caustica.mixins.json").read_text(encoding="utf-8"))
    mixins["compatibilityLevel"] = "JAVA_17"
    # Vulkan presenting: the plugin applies these only with present=vulkan and without Super Resolution.
    mixins["client"] += ["TextureAtlasAccessor", "RenderBuffersMixin", "WindowAccessor", "PresentWindowMixin", "PresentSwapMixin",
                         "PresentTargetMixin", "PresentLoopMixin",
                         # second compatibility layer (forge/DirectDraws)
                         "BufferUploaderMixin", "BufferSourceFlushMixin", "VertexBufferDrawMixin", "ParticleGlSkipMixin", "GlTerrainSkipMixin", "DhGlTerrainSkipMixin",
                         "AnimUploadMixin", "AnimTickMixin",
                         # Physics Mod pieces (forge/PhysicsModCompat)
                         "PhysicsModUploadMixin", "PhysicsModRenderMixin"]
    mixins["plugin"] = "dev.comfyfluffy.caustica.forge.PresentMixinPlugin"
    z.writestr("caustica.mixins.json", json.dumps(mixins, indent=2))
    z.write(ROOT.parent / "LICENSE-VMA.txt", "META-INF/LICENSE-VMA.txt")
    z.write(PROJECT / "THIRD_PARTY_NOTICES.md", "META-INF/THIRD_PARTY_NOTICES.md")
    for name in ("LICENSE.md", "COPYING", "COPYING.LESSER"):
        z.write(PROJECT / name, "META-INF/" + name)
    z.write(spv, "caustica/rt/extvk_world.comp.spv")
    z.write(hdr_spv, "caustica/rt/extvk_hdr.comp.spv")
    with zipfile.ZipFile(release) as r:
        # Streamline needs the game's own swapchain, so it stays out; DLSS-G goes through NGX directly
        # (rt/host/ExternalFrameGeneration), and 3x/4x through the MFG bootstrap (rt/host/ExternalMfg).
        wanted = [n for n in r.namelist() if not n.endswith("/") and n not in ("caustica/rt/extvk_world.comp.spv", "caustica/rt/extvk_hdr.comp.spv")
                  and n.startswith(("caustica/rt/", "caustica/color/", "assets/caustica/textures/",
                                    "caustica/natives/", "caustica/bootstrap/", "assets/caustica/lang/"))]
        assert "caustica/natives/windows-x64/nvngx_dlssg.dll" in wanted, "the 26.2 jar has no DLSS-G model"
        assert "caustica/bootstrap/windows-x64/caustica_mfg_agent.dll" in wanted, "the 26.2 jar has no MFG bootstrap"
        for n in wanted:
            z.writestr(n, r.read(n))
    with zipfile.ZipFile(work / "renamed.jar") as r:
        for n in sorted(r.namelist()):
            if n.endswith(".class"):
                z.writestr(n, r.read(n))
with zipfile.ZipFile(jar) as z:
    assert z.testzip() is None and len(z.namelist()) == len(set(z.namelist()))
    versions = {int.from_bytes(z.read(n)[6:8], "big") for n in z.namelist() if n.endswith(".class")}
print("built", jar.name, jar.stat().st_size, "bytes, class versions", versions, "sha256", hashlib.sha256(jar.read_bytes()).hexdigest()[:16])
