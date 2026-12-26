#!/usr/bin/env bash
set -euo pipefail

example_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
runtime_jar="${1:-$example_dir/../../lwjgl3/build/libs/javedi-1.0.0.jar}"
if [[ $# -gt 1 || ! -f "$runtime_jar" ]]; then
    printf '用法：bash build.sh [包含 Mixin 和运行时 API 的 runtime.jar]\n' >&2
    exit 2
fi

javac_command=javac
jar_command=jar
if [[ -n "${JAVA_HOME:-}" ]]; then
    javac_command="$JAVA_HOME/bin/javac"
    jar_command="$JAVA_HOME/bin/jar"
fi

build_dir="$example_dir/build"
mkdir -p "$build_dir/classes" "$build_dir/mods"
"$javac_command" --release 25 -proc:none -encoding UTF-8 -cp "$runtime_jar" \
    -d "$build_dir/classes" "$example_dir/src/main/java/example/gamemod/mixin/NudgeMixin.java"
"$jar_command" --create --file "$build_dir/mods/example-nudge.jar" \
    -C "$build_dir/classes" example/gamemod/mixin/NudgeMixin.class \
    -C "$example_dir/src/main/resources" javedi.mod.json \
    -C "$example_dir/src/main/resources" example-nudge.mixins.json
printf '已构建 %s\n' "$build_dir/mods/example-nudge.jar"
