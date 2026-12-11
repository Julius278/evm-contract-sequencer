#!/usr/bin/env python3
"""Checks the dependencies an application gets with the published artifacts against the OSV database.

    osv-check.py <version> [artifactId ...]      (default: evm-contract-sequencer-spring-boot-starter)

Resolves the runtime dependencies like a consumer would (a throwaway project that only depends on the artifacts,
without our parent or the Spring Boot dependency management, after `mvn install`), queries https://osv.dev for
every resolved version and exits with 1 on a known vulnerability that is not listed in .github/osv-ignore.txt
(one advisory id per line, # comments). Maven: the command in $MVN, default "mvn". Used by .github/workflows/ci.yml.
"""
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.request

GROUP = "io.github.julius278"
IGNORE_FILE = os.path.join(os.path.dirname(__file__), "..", "osv-ignore.txt")


def resolve(version, artifacts):
    with tempfile.TemporaryDirectory() as tmp:
        deps = "".join(f"<dependency><groupId>{GROUP}</groupId><artifactId>{a}</artifactId><version>{version}</version></dependency>"
                       for a in artifacts)
        with open(os.path.join(tmp, "pom.xml"), "w") as f:
            f.write('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
                    f'<groupId>consumer</groupId><artifactId>consumer</artifactId><version>1</version><dependencies>{deps}</dependencies></project>')
        out = os.path.join(tmp, "deps.txt")
        subprocess.run([os.environ.get("MVN", "mvn"), "-B", "-q", "dependency:list", "-DincludeScope=runtime", f"-DoutputFile={out}"],
                       cwd=tmp, check=True)
        found = []
        for line in open(out):
            m = re.match(r"\s+([\w.\-]+):([\w.\-]+):jar(?::[\w.\-]+)?:([\w.\-]+):\w+", line)
            if m and m.group(1) != GROUP:
                found.append((m.group(1), m.group(2), m.group(3)))
        return found


def query(deps):
    body = json.dumps({"queries": [{"package": {"name": f"{g}:{a}", "ecosystem": "Maven"}, "version": v} for g, a, v in deps]})
    request = urllib.request.Request("https://api.osv.dev/v1/querybatch", data=body.encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return [[v["id"] for v in r.get("vulns", [])] for r in json.load(response)["results"]]


def main(version, *artifacts):
    artifacts = artifacts or ("evm-contract-sequencer-spring-boot-starter",)
    ignored = set()
    if os.path.exists(IGNORE_FILE):
        ignored = {line.split("#")[0].strip() for line in open(IGNORE_FILE)} - {""}
    deps = resolve(version, artifacts)
    findings = [(dep, [i for i in ids if i not in ignored]) for dep, ids in zip(deps, query(deps))]
    findings = [(dep, ids) for dep, ids in findings if ids]
    print(f"{len(deps)} runtime dependencies of {', '.join(artifacts)} {version} checked against osv.dev")
    for (g, a, v), ids in findings:
        print(f"::error::{g}:{a}:{v} has known vulnerabilities: {' '.join(ids)} (https://osv.dev/vulnerability/{ids[0]})")
    if ignored:
        print(f"ignored (.github/osv-ignore.txt): {' '.join(sorted(ignored))}")
    return 1 if findings else 0


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
