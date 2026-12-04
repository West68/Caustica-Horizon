# Offline build for NeoForge 1.21.1 (Java 21): the external Vulkan preview and the first part of the full renderer.
# Converts the main source tree with ../legacy/transform.py, then adds ../legacy/src and this folder's src.
# Shaders, generated shader records, textures and DLSS files come from the finished 26.2 build, so build that
# first. Downloads nothing.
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
MAIN = PROJECT / "versions/26.2/build"
LIB = setting("CAUSTICA_MC_DIR", "the .minecraft folder with NeoForge 21.1.250 installed") / "libraries"
SR = setting("CAUSTICA_SR_JAR", "a Super Resolution 1.20.1 jar (for its LWJGL VMA copy)")
JDK = setting("CAUSTICA_JDK21", "the bin folder of a Java 21 (or newer) JDK")
NEO, FML, BUS, MCP = "21.1.250", "4.0.44", "8.0.5", "1.21.1-20240808.144430"
LWJGL_VMA_SHA1 = "ac9dd9738fee486984a965fd7a6f8fe0a6be36f2"  # the copy in the SR jar (Windows and Linux in one jar)
LWJGL_VULKAN_SHA1 = "e35906651a321f80f8b140fde29e35bd0d794601"  # org.lwjgl:lwjgl-vulkan:3.3.4 on Maven Central
LOW_PRIORITY = 0x00004000
VERSION = re.search(r"^mod_version=(.+)$", (PROJECT / "gradle.properties").read_text(encoding="utf-8"), re.M).group(1).strip()

work, out = ROOT / "work", ROOT / "out"
shutil.rmtree(work, ignore_errors=True)
(work / "classes").mkdir(parents=True)
out.mkdir(exist_ok=True)

with zipfile.ZipFile(SR) as z:
    vulkan = z.read("META-INF/jarjar/lwjgl-vulkan-3.3.4.jar")
assert hashlib.sha1(vulkan).hexdigest() == LWJGL_VULKAN_SHA1, "not the official LWJGL jar"
(work / "lwjgl-vulkan-3.3.4.jar").write_bytes(vulkan)
with zipfile.ZipFile(SR) as z:
    vma = z.read("META-INF/jarjar/lwjgl-vma-3.3.4-merged.jar")
assert hashlib.sha1(vma).hexdigest() == LWJGL_VMA_SHA1, "the VMA library has changed"
(work / "lwjgl-vma-3.3.4.jar").write_bytes(vma)
records = sorted((MAIN / "generated/sources/shaderRecords").rglob("*.java"))
release = MAIN / f"release/Caustica-Horizon-26.2-fabric-{VERSION}.jar"
assert records and release.exists(), "build 26.2 first"
newest_source = max(f.stat().st_mtime for d in ("src/main", "shaders") for f in (PROJECT / d).rglob("*") if f.is_file())
assert release.stat().st_mtime > newest_source, "the 26.2 build is older than the source; build it first"


def library(path, name_suffix=""):
    group, name, version = path.rsplit("/", 2)
    return LIB / group / name / version / f"{name}-{version}{name_suffix}.jar"


# Exactly the versions of the game (Mojang's version file) and of NeoForge 21.1 (its userdev config).
cp = [work / "lwjgl-vulkan-3.3.4.jar", work / "lwjgl-vma-3.3.4.jar",
      LIB / f"net/neoforged/neoforge/{NEO}/neoforge-{NEO}-client.jar",  # patched game classes win over the plain ones
      LIB / f"net/neoforged/neoforge/{NEO}/neoforge-{NEO}-universal.jar",
      LIB / f"net/minecraft/client/{MCP}/client-{MCP}-srg.jar",
      library(f"net/neoforged/fancymodloader/loader/{FML}"), library(f"net/neoforged/bus/{BUS}"),
      library("net/neoforged/mergetool/2.0.0", "-api"),
      *[library(p) for p in (
          "org/lwjgl/lwjgl/3.3.3", "org/lwjgl/lwjgl-opengl/3.3.3", "org/lwjgl/lwjgl-glfw/3.3.3", "org/lwjgl/lwjgl-stb/3.3.3",
          "com/electronwill/night-config/core/3.8.3", "com/electronwill/night-config/toml/3.8.3",
          "net/fabricmc/sponge-mixin/0.15.2+mixin.0.8.7", "org/apache/maven/maven-artifact/3.8.5", "cpw/mods/securejarhandler/3.0.8",
          "org/joml/joml/1.10.5", "org/slf4j/slf4j-api/2.0.9", "com/mojang/datafixerupper/8.0.16", "com/mojang/brigadier/1.3.10",
          "net/java/dev/jna/jna/5.14.0", "net/java/dev/jna/jna-platform/5.14.0", "com/google/guava/guava/32.1.2-jre",
          "it/unimi/dsi/fastutil/8.5.12", "com/mojang/authlib/6.0.54", "com/google/code/gson/gson/2.10.1")]]
missing = [str(p) for p in cp if not p.exists()]
assert not missing, missing


def run(*cmd):
    r = subprocess.run([str(c) for c in cmd], capture_output=True, text=True, encoding="utf-8", errors="replace", creationflags=LOW_PRIORITY)
    text = (r.stdout + r.stderr).strip()
    if text:
        print(text[-6000:])
    if r.returncode:
        sys.exit(f"{pathlib.Path(str(cmd[0])).name} failed: {r.returncode}")


spec = importlib.util.spec_from_file_location("transform", LEGACY / "transform.py")
transform = importlib.util.module_from_spec(spec)
spec.loader.exec_module(transform)
sources = transform.run(PROJECT, work / "src") + records + sorted((LEGACY / "src").rglob("*.java")) + sorted((ROOT / "src").rglob("*.java"))
packages = [re.sub(r".*/dev/comfyfluffy/", "", s.as_posix()) for s in sources]
assert len(packages) == len(set(packages)), "a class exists twice: " + str({p for p in packages if packages.count(p) > 1})
quote = lambda p: '"' + pathlib.Path(p).as_posix() + '"'
args = work / "javac.args"
args.write_text("\n".join(["--release 21", "-encoding UTF-8", "-proc:none", "-g", "-Xmaxerrs 20000", "-d " + quote(work / "classes"),
                           '-cp "' + ";".join(p.as_posix() for p in cp) + '"'] + [quote(s) for s in sources]), encoding="utf-8")
run(JDK / "javac.exe", "-J-Dfile.encoding=UTF-8", "-J-Duser.language=en", "-J-Dstderr.encoding=UTF-8", "@" + str(args))

sdk = os.environ.get("VULKAN_SDK")
tool = lambda n: pathlib.Path(sdk) / "Bin" / (n + ".exe") if sdk else n
spv = work / "extvk_world.comp.spv"
run(tool("glslangValidator"), "-V", "--target-env", "vulkan1.2", PROJECT / "shaders/extvk/extvk_world.comp", "-o", spv)
run(tool("spirv-val"), "--target-env", "vulkan1.2", spv)
hdr_spv = work / "extvk_hdr.comp.spv"  # HDR10 output of the Vulkan presenter (extvk/ExtVkHdr)
run(tool("glslangValidator"), "-V", "--target-env", "vulkan1.2", PROJECT / "shaders/extvk/extvk_hdr.comp", "-o", hdr_spv)
run(tool("spirv-val"), "--target-env", "vulkan1.2", hdr_spv)

toml = f'''modLoader = "javafml"
loaderVersion = "[4,)"
license = "LGPL-3.0-or-later"

[[mods]]
modId = "caustica"
version = "{VERSION}"
displayName = "Caustica Horizon"
authors = "ComfyFluffy, Ruiwen68"
description = "Caustica Horizon external Vulkan test version: hardware ray tracing next to the game's OpenGL renderer. Off by default, see config/caustica-extvk.properties."

[[mixins]]
config = "caustica.mixins.json"

[[dependencies.caustica]]
modId = "minecraft"
type = "required"
versionRange = "[1.21.1]"
ordering = "NONE"
side = "CLIENT"

[[dependencies.caustica]]
modId = "neoforge"
type = "required"
versionRange = "[21.1,)"
ordering = "NONE"
side = "CLIENT"
'''
jarjar = {"jars": [{"identifier": {"group": "org.lwjgl", "artifact": "lwjgl-vulkan"},
                    "version": {"range": "[3.3.4,)", "artifactVersion": "3.3.4"},
                    "path": "META-INF/jarjar/lwjgl-vulkan-3.3.4.jar", "isObfuscated": False},
                   {"identifier": {"group": "org.lwjgl", "artifact": "lwjgl-vma"},
                    "version": {"range": "[3.3.4,)", "artifactVersion": "3.3.4"},
                    "path": "META-INF/jarjar/lwjgl-vma-3.3.4.jar", "isObfuscated": False}]}
jar = out / f"Caustica-Horizon-1.21.1-neoforge-{VERSION}.jar"
with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nAutomatic-Module-Name: caustica\r\n\r\n")
    z.writestr("META-INF/neoforge.mods.toml", toml)
    z.writestr("META-INF/jarjar/metadata.json", json.dumps(jarjar, indent=2))
    z.writestr(zipfile.ZipInfo("META-INF/jarjar/lwjgl-vulkan-3.3.4.jar"), vulkan)  # stored, like other nested jars
    z.writestr(zipfile.ZipInfo("META-INF/jarjar/lwjgl-vma-3.3.4.jar"), vma)
    z.write(ROOT / "caustica.mixins.json", "caustica.mixins.json")
    z.write(ROOT.parent / "LICENSE-LWJGL.txt", "META-INF/LICENSE-LWJGL.txt")
    z.writestr("pack.mcmeta", json.dumps({"pack": {"description": "Caustica Horizon", "pack_format": 34}}))
    z.write(ROOT.parent / "LICENSE-VMA.txt", "META-INF/LICENSE-VMA.txt")
    z.write(PROJECT / "THIRD_PARTY_NOTICES.md", "META-INF/THIRD_PARTY_NOTICES.md")
    for name in ("LICENSE.md", "COPYING", "COPYING.LESSER"):
        z.write(PROJECT / name, "META-INF/" + name)
    z.write(spv, "caustica/rt/extvk_world.comp.spv")
    z.write(hdr_spv, "caustica/rt/extvk_hdr.comp.spv")
    with zipfile.ZipFile(release) as r:
        # Streamline and the frame generation model cannot be used here.
        wanted = [n for n in r.namelist() if not n.endswith("/") and n not in ("caustica/rt/extvk_world.comp.spv", "caustica/rt/extvk_hdr.comp.spv")
                  and (n.startswith(("caustica/rt/", "caustica/color/", "assets/caustica/textures/"))
                       or n.startswith("caustica/natives/") and "dlssg" not in n)]
        for n in wanted:
            z.writestr(n, r.read(n))
    for f in sorted((work / "classes").rglob("*.class")):
        z.write(f, f.relative_to(work / "classes").as_posix())
with zipfile.ZipFile(jar) as z:
    assert z.testzip() is None and len(z.namelist()) == len(set(z.namelist()))
    versions = {int.from_bytes(z.read(n)[6:8], "big") for n in z.namelist() if n.endswith(".class")}
print("built", jar.name, jar.stat().st_size, "bytes, class versions", versions, "sha256", hashlib.sha256(jar.read_bytes()).hexdigest()[:16])
