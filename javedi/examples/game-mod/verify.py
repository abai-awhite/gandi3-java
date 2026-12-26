#!/usr/bin/env python3
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


example = Path(__file__).resolve().parent
root = example.parent.parent
parser = argparse.ArgumentParser(description="验证预构建的外置 Mod 示例")
parser.add_argument("runtime", nargs="?", type=Path,
                    default=root / "lwjgl3/build/libs/javedi-1.0.0.jar")
args = parser.parse_args()
runtime = args.runtime.resolve()
project = root / "examples/java-blocks.sb3"
extensions = root / "examples/java-blocks/build/extensions"
mod = example / "build/mods/example-nudge.jar"
for path in (runtime, project, extensions / "example-blocks.jar", mod):
    if not path.is_file():
        parser.error(f"缺少预构建文件 {path}")

java_home = os.environ.get("JAVA_HOME")
java = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java_home else "java"


def run(jar, *arguments, cwd, expected=0):
    command = [java, "-jar", str(jar), *(str(arg) for arg in arguments)]
    result = subprocess.run(command, cwd=cwd, capture_output=True, text=True,
                            encoding="utf-8", errors="replace")
    if result.returncode != expected:
        raise AssertionError(f"命令退出码 {result.returncode}，预期 {expected}\n{command}\n"
                             f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
    return result


def state(result):
    for line in result.stdout.splitlines():
        try:
            value = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(value, dict) and "targets" in value:
            return value
    raise AssertionError(f"未找到游戏状态 JSON\n{result.stdout}\n{result.stderr}")


def check_state(value, x):
    assert value["unsupportedOpcodes"] == [], value
    targets = [target for target in value["targets"] if target["name"] == "Java blocks"]
    assert len(targets) == 1 and targets[0]["x"] == x, value
    variables = targets[0]["variables"].values()
    assert any(variable["name"] == "result" and variable["value"] == 42
               for variable in variables), value


def make_jar(path, files):
    with zipfile.ZipFile(path, "w") as jar:
        for name, contents in files.items():
            jar.writestr(name, contents)


def metadata(identifier, config):
    return json.dumps({"id": identifier, "version": "1.0.0", "mixins": [config]})


with tempfile.TemporaryDirectory(prefix="javedi-mod-verify-") as temp:
    directory = Path(temp)
    elsewhere = directory / "elsewhere"
    elsewhere.mkdir()
    mods = directory / "mods"
    mods.mkdir()
    game = directory / "game.jar"
    run(runtime, "--pack", project, game, "--extensions", extensions, cwd=elsewhere)
    original_hash = hashlib.sha256(game.read_bytes()).digest()
    game_args = ("--headless", "--frames", "3", "--state")

    baseline = state(run(game, *game_args, cwd=elsewhere))
    check_state(baseline, 47)
    shutil.copy2(mod, mods / mod.name)
    mod_state = state(run(game, *game_args, cwd=elsewhere))
    check_state(mod_state, 50)
    disabled = state(run(game, *game_args, "--no-mods", cwd=elsewhere))
    assert disabled == baseline, (disabled, baseline)
    explicit_mods = elsewhere / "explicit-mods"
    explicit_mods.mkdir()
    shutil.copy2(mod, explicit_mods / mod.name)
    (mods / mod.name).unlink()
    assert state(run(game, *game_args, cwd=elsewhere)) == baseline
    assert state(run(game, *game_args, "--mods", explicit_mods, cwd=elsewhere)) == mod_state

    bad = elsewhere / "bad-mods"
    bad.mkdir()
    bad_jar = bad / "bad.jar"
    cases = [
        {"placeholder": ""},
        {"javedi.mod.json": metadata("missing-config", "missing.json")},
        {"javedi.mod.json": metadata("invalid-config", "invalid.mixins.json"),
         "invalid.mixins.json": "{invalid"},
    ]
    for files in cases:
        make_jar(bad_jar, files)
        result = run(game, *game_args, "--mods", bad, cwd=elsewhere, expected=2)
        assert not any('"targets"' in line for line in result.stdout.splitlines()), result.stdout

    shutil.copy2(mod, bad / "first.jar")
    shutil.copy2(mod, bad / "second.jar")
    bad_jar.unlink()
    result = run(game, *game_args, "--mods", bad, cwd=elsewhere, expected=2)
    assert not any('"targets"' in line for line in result.stdout.splitlines()), result.stdout
    assert "example-nudge" in result.stderr, result.stderr

    # 打包入口与运行入口共用 JAR 所在目录，但不会加载其中的玩家 Mod。
    bad_pack_dir = elsewhere / "pack-with-bad-mods"
    bad_pack_dir.mkdir()
    shutil.copy2(runtime, bad_pack_dir / "runtime.jar")
    shutil.copytree(bad, bad_pack_dir / "mods")
    packed = bad_pack_dir / "packed.jar"
    run(bad_pack_dir / "runtime.jar", "--pack", project, packed,
        "--extensions", extensions, cwd=elsewhere)
    assert packed.is_file()
    assert hashlib.sha256(game.read_bytes()).digest() == original_hash

print("外置 Mod 端到端验证通过")
