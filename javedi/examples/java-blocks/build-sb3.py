"""生成可在 Gandi Web 编辑器和 Java 运行时执行的自定义积木示例。"""
import copy
import json
from pathlib import Path
from urllib.parse import quote
import zipfile


example_dir = Path(__file__).resolve().parent
examples_dir = example_dir.parent
with zipfile.ZipFile(examples_dir / "native-demo.sb3") as source:
    original = json.loads(source.read("project.json"))
    stage, sprite = copy.deepcopy(original["targets"][:2])
    assets = {
        costume["md5ext"]: source.read(costume["md5ext"])
        for target in (stage, sprite)
        for costume in target["costumes"]
    }


def block(opcode, parent=None, next_id=None, inputs=None, fields=None):
    return {
        "opcode": opcode,
        "next": next_id,
        "parent": parent,
        "inputs": inputs or {},
        "fields": fields or {},
        "shadow": False,
        "topLevel": parent is None,
    }


def number(value):
    return [1, [4, str(value)]]


sprite.update(name="Java blocks", x=0, y=0, variables={"result-id": ["result", 0]})
sprite["blocks"] = {
    "flag": {
        **block("event_whenflagclicked", next_id="set-result"),
        "x": 40,
        "y": 40,
    },
    "set-result": block(
        "data_setvariableto", "flag", "set-x",
        inputs={"VALUE": [3, "double-21", [4, "0"]]},
        fields={"VARIABLE": ["result", "result-id"]},
    ),
    "double-21": block("example_double", "set-result", inputs={"VALUE": number(21)}),
    "set-x": block("motion_setx", "set-result", "move-5", inputs={"X": [2, "result-value"]}),
    "result-value": block("data_variable", "set-x", fields={"VARIABLE": ["result", "result-id"]}),
    "move-5": block("example_move", "set-x", "wait-0", inputs={"DX": number(5)}),
    "wait-0": block("example_wait", "move-5", inputs={"SECONDS": number(0)}),
}

extension_source = (example_dir / "editor-extension.js").read_text(encoding="utf-8")
project = {
    "targets": [stage, sprite],
    "monitors": [],
    "extensions": ["example"],
    "extensionURLs": {"example": "data:text/javascript," + quote(extension_source, safe="")},
    "meta": {"semver": "3.0.0", "vm": "javedi-java-blocks-example", "agent": "javedi"},
}
output = examples_dir / "java-blocks.sb3"
with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
    archive.writestr("project.json", json.dumps(project, ensure_ascii=False, indent=2))
    for filename, content in assets.items():
        archive.writestr(filename, content)
print(output)
