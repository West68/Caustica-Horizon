"""Launch an isolated test process with direct file handles, never PowerShell output pipes.
The caller supplies an explicit executable/argument list, working directory and capture paths.
"""
import json, os, subprocess, sys
from pathlib import Path
spec=json.loads(Path(sys.argv[1]).read_text(encoding="utf-8-sig"))
env=os.environ.copy();env.update(spec.get("environment",{}))
with open(spec["stdout"],"wb") as out, open(spec["stderr"],"wb") as err:
    process=subprocess.Popen([spec["executable"],*spec["arguments"]],cwd=spec["cwd"],
        env=env,stdin=subprocess.DEVNULL,stdout=out,stderr=err,
        creationflags=subprocess.CREATE_NO_WINDOW if os.name=="nt" else 0)
print(process.pid)
