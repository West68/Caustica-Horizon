"""Names for Forge 1.20.1, which runs with its own ("SRG") member names. Uses only files Forge has already installed.

The game is renamed to Mojang's names for compiling, and the compiled classes are renamed back, both with Forge's
own ForgeAutoRenamingTool. Class names are the same on both sides.
"""
import pathlib
import re
import subprocess
import zipfile

PRIMITIVES = {"int": "I", "boolean": "Z", "float": "F", "double": "D", "long": "J", "byte": "B", "short": "S", "char": "C", "void": "V"}


class Names:
    def __init__(self, lib, mcp):
        """Mojang name -> obfuscated name (Mojang's file), obfuscated name -> SRG name (Forge's file)."""
        self.classes, members, owner = {}, [], None
        for line in (lib / f"net/minecraft/client/{mcp}/client-{mcp}-mappings.txt").read_text(encoding="utf-8").splitlines():
            if line.startswith("#"):
                continue
            if not line.startswith(" "):
                owner, obf = line.rstrip(":").split(" -> ")
                self.classes[owner] = obf
                continue
            left, obf = line.strip().split(" -> ")
            result, name = re.sub(r"^(\d+:)+", "", left).split(" ", 1)
            members.append((owner, result, name, obf))
        srg, current = {}, None
        merged = lib / f"de/oceanlabs/mcp/mcp_config/{mcp}/mcp_config-{mcp}-mappings-merged.txt"
        for line in merged.read_text(encoding="utf-8").splitlines()[1:]:
            if line.startswith("\t\t"):
                continue
            parts = line.strip().split(" ")
            if not line.startswith("\t"):
                current = parts[0]
            elif len(parts) == 3:
                srg[current, parts[0], parts[1]] = parts[2]
            elif len(parts) == 2:
                srg[current, parts[0], None] = parts[1]

        # (class, mojang name, descriptor with Mojang's class names or None) -> SRG name
        self.members = {}
        for owner, result, name, obf in members:
            if "(" in name:
                name, params = name.rstrip(")").split("(")
                params = [p for p in params.split(",") if p]
                key = "(" + "".join(self._type(p, True) for p in params) + ")" + self._type(result, True)
                desc = "(" + "".join(self._type(p, False) for p in params) + ")" + self._type(result, False)
            else:
                key = desc = None
            found = srg.get((self.classes[owner].replace(".", "/"), obf, key))
            if found and found != name and re.fullmatch(r"[mf]_\d+_", found):
                self.members[owner.replace(".", "/"), name, desc] = found
        assert len(self.members) > 50000, f"only {len(self.members)} names"

    def _type(self, t, obfuscated):
        dims = 0
        while t.endswith("[]"):
            t, dims = t[:-2], dims + 1
        return "[" * dims + (PRIMITIVES.get(t) or "L" + (self.classes.get(t, t) if obfuscated else t).replace(".", "/") + ";")

    def srg(self, owner, name, desc=None):
        """SRG name of one member, for the few places where it appears as text (mixins, reflection)."""
        owner = owner.replace(".", "/")
        if desc is None:
            found = {v for (o, n, d), v in self.members.items() if o == owner and n == name and d is None}
        elif desc == "*":
            found = {v for (o, n, d), v in self.members.items() if o == owner and n == name and d is not None}
        else:
            found = {v for (o, n, d), v in self.members.items() if (o, n, d) == (owner, name, desc)}
        assert len(found) == 1, f"{owner}.{name} {desc}: {found}"
        return found.pop()

    def write(self, path, to_srg):
        """A TSRG file; methods need descriptors, and class names do not change."""
        by_class = {}
        for (owner, name, desc), srg in self.members.items():
            a, b = (name, srg) if to_srg else (srg, name)
            by_class.setdefault(owner, []).append(f"\t{a} {b}" if desc is None else f"\t{a} {desc} {b}")
        with open(path, "w", encoding="utf-8", newline="\n") as out:
            for owner in sorted(by_class):
                out.write(f"{owner} {owner}\n" + "\n".join(sorted(by_class[owner])) + "\n")


def rename(java, lib, source, target, mapping, libraries):
    tool = lib / "net/minecraftforge/ForgeAutoRenamingTool/0.1.22/ForgeAutoRenamingTool-0.1.22-all.jar"
    command = [java, "-jar", tool, "--input", source, "--output", target, "--map", mapping]
    for library in libraries:
        command += ["--lib", library]
    r = subprocess.run([str(c) for c in command], capture_output=True, text=True, encoding="utf-8", errors="replace", creationflags=0x4000)
    assert r.returncode == 0 and target.exists(), f"renaming {source.name} failed: {(r.stdout + r.stderr)[-1500:]}"


def leftovers(jar, pattern, limit=10):
    """Names matching the pattern that are still in the classes of a jar."""
    found = set()
    with zipfile.ZipFile(jar) as z:
        for n in z.namelist():
            if n.endswith(".class"):
                found |= {(m.decode(), n) for m in re.findall(pattern, z.read(n))}
    return sorted(found)[:limit], len({name for name, _ in found})
