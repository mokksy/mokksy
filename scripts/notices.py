#!/usr/bin/env python3
"""Prints the licence texts of the third-party crates linked into mokksy."""
import json, pathlib, re, subprocess

root = pathlib.Path(__file__).resolve().parent.parent
meta = json.loads(subprocess.check_output(["cargo", "metadata", "--format-version", "1", "--locked"], cwd=root / "rust"))
packages = {p["id"]: p for p in meta["packages"]}
nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
todo = [i for i, p in packages.items() if p["name"] == "mokksy"]
seen = set()
while todo:
    i = todo.pop()
    if i not in seen:
        seen.add(i)
        # normal dependencies only: dev and build dependencies are not shipped
        todo += [d["pkg"] for d in nodes[i]["deps"] if any(k["kind"] is None for k in d["dep_kinds"])]

print("The mokksy binary includes these third-party crates, each under its own licence.\n")
for p in sorted((packages[i] for i in seen if packages[i]["source"]), key=lambda p: (p["name"], p["version"])):
    print("=" * 78)
    print(p["name"], p["version"], f"({p['license']})", p["repository"] or "")
    for f in sorted(pathlib.Path(p["manifest_path"]).parent.iterdir()):
        if f.is_file() and re.match(r"licen[cs]e|copying|notice|unlicense|copyright", f.name, re.I):
            print("\n" + f.read_text(errors="replace").strip() + "\n")
