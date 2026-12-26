#!/usr/bin/env bash
set -euo pipefail

example_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
runtime_jar="${1:-$example_dir/../../lwjgl3/build/libs/javedi-1.0.0.jar}"
if [[ $# -gt 1 || ! -f "$runtime_jar" ]]; then
    printf '用法：bash build.sh [包含 BlockExtension API 的 runtime.jar]\n' >&2
    exit 2
fi

javac_command=javac
jar_command=jar
if [[ -n "${JAVA_HOME:-}" ]]; then
    javac_command="$JAVA_HOME/bin/javac"
    jar_command="$JAVA_HOME/bin/jar"
fi

build_dir="$example_dir/build"
mkdir -p "$build_dir/classes" "$build_dir/extensions"
"$javac_command" --release 25 -encoding UTF-8 -cp "$runtime_jar" \
    -d "$build_dir/classes" "$example_dir/src/main/java/example/ExampleExtension.java"
"$jar_command" --create --file "$build_dir/extensions/example-blocks.jar" \
    -C "$build_dir/classes" example -C "$example_dir/src/main/resources" META-INF/services
printf '已构建 %s\n' "$build_dir/extensions/example-blocks.jar"
