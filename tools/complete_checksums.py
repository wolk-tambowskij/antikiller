#!/usr/bin/env python3
"""Adds the files that `gradle --write-verification-metadata` leaves out of the checksum list.

Gradle does not record some parent POMs and BOMs, although it does verify them when its cache is
empty, as it is in GitHub Actions. Run a build with an empty cache and lenient verification, then
this script on that cache:

    export GRADLE_USER_HOME=$(mktemp -d)
    ./gradlew --dependency-verification lenient testDebugUnitTest :analyzer:test lintDebug \\
        :app:assembleDebug :app:assembleDebugAndroidTest
    python3 tools/complete_checksums.py "$GRADLE_USER_HOME"

A file whose checksum differs from the recorded one is an error and is never overwritten.
"""
import hashlib
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

METADATA = Path(__file__).resolve().parent.parent / "gradle/verification-metadata.xml"
NS = "https://schema.gradle.org/dependency-verification"


def tag(name: str) -> str:
    return f"{{{NS}}}{name}"


def main(gradle_home: str) -> int:
    ET.register_namespace("", NS)
    ET.register_namespace("xsi", "http://www.w3.org/2001/XMLSchema-instance")
    tree = ET.parse(METADATA)
    components = tree.getroot().find(tag("components"))
    index = {(c.get("group"), c.get("name"), c.get("version")): c for c in components}
    added, different = 0, []

    # files-2.1/<group>/<name>/<version>/<sha1>/<file>
    for file in sorted(Path(gradle_home, "caches/modules-2/files-2.1").glob("*/*/*/*/*")):
        group, name, version, _, artifact_name = file.parts[-5:]
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        component = index.get((group, name, version))
        if component is None:
            component = ET.SubElement(components, tag("component"), group=group, name=name, version=version)
            index[group, name, version] = component
        artifact = next((a for a in component if a.get("name") == artifact_name), None)
        if artifact is None:
            artifact = ET.SubElement(component, tag("artifact"), name=artifact_name)
            ET.SubElement(artifact, tag("sha256"), value=digest, origin="Added by tools/complete_checksums.py")
            component[:] = sorted(component, key=lambda a: a.get("name"))
            added += 1
        elif digest not in {e.get("value") for e in artifact.iter()}:
            different.append(f"{group}:{name}:{version} {artifact_name}")

    if different:
        print("Checksums differ, nothing written:", *different, sep="\n  ")
        return 1
    components[:] = sorted(components, key=lambda c: (c.get("group"), c.get("name"), c.get("version")))
    ET.indent(tree, "   ")
    # Same formatting as Gradle's own, so that the next update gives a readable diff.
    text = ET.tostring(tree.getroot(), encoding="unicode").replace(" />", "/>")
    METADATA.write_text(f'<?xml version="1.0" encoding="UTF-8"?>\n{text}\n', encoding="UTF-8")
    print(f"added: {added}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
