"""Bundle a Java-only residency experiment with the verified golden native/SPIR-V payloads."""
import hashlib
import sys
import zipfile
from pathlib import Path

source, golden, target = map(Path, sys.argv[1:4])
target.parent.mkdir(parents=True, exist_ok=True)

def protected(name):
    return name.lower().endswith((".dll", ".spv"))

with zipfile.ZipFile(source) as built, zipfile.ZipFile(golden) as stable, zipfile.ZipFile(target, "w") as output:
    entries = {entry.filename: entry for entry in stable.infolist() if protected(entry.filename)}
    for entry in built.infolist():
        if entry.filename in entries:
            output.writestr(entries.pop(entry.filename), stable.read(entry.filename))
        elif not protected(entry.filename):
            output.writestr(entry, built.read(entry.filename))
    for entry in entries.values():
        output.writestr(entry, stable.read(entry.filename))

with zipfile.ZipFile(golden) as stable, zipfile.ZipFile(target) as candidate:
    names = {name for name in stable.namelist() if protected(name)}
    assert names == {name for name in candidate.namelist() if protected(name)}
    assert all(stable.read(name) == candidate.read(name) for name in names)

print(f"{target.name}: {hashlib.sha256(target.read_bytes()).hexdigest().upper()} ({len(names)} native/SPIR-V payloads identical)")
