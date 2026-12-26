"""Build the silent, original sb3 fixture used for native runtime smoke tests."""
import hashlib
import json
from pathlib import Path
import struct
import zipfile
import zlib


def png(width, height, pixel):
    def chunk(kind, payload):
        return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload))
    rows = b"".join(b"\0" + bytes(channel for x in range(width) for channel in pixel(x, y)) for y in range(height))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def literal(value):
    return [1, [4, str(value)]]


def block(opcode, next_id=None, inputs=None, fields=None, top=False):
    return {"opcode": opcode, "next": next_id, "parent": None, "inputs": inputs or {}, "fields": fields or {}, "shadow": False, "topLevel": top}


assets = {}


def costume(name, data, width, height, data_format="png"):
    asset_id = hashlib.md5(data).hexdigest()
    filename = asset_id + "." + data_format
    assets[filename] = data
    return {"name": name, "assetId": asset_id, "dataFormat": data_format, "md5ext": filename, "bitmapResolution": 1, "rotationCenterX": width / 2, "rotationCenterY": height / 2}


backdrop = costume("Grid", png(480, 360, lambda x, y: (218, 229, 240, 255) if x % 40 == 0 or y % 40 == 0 else (244, 248, 252, 255)), 480, 360)
arrow = costume("Arrow", png(48, 48, lambda x, y: (28, 137, 158, 255) if (8 <= x <= 27 and 18 <= y <= 29) or (24 <= x <= 41 and abs(y - 23.5) <= (41 - x) * 0.8) else (0, 0, 0, 0)), 48, 48)
svg = b'<svg xmlns="http://www.w3.org/2000/svg" width="48" height="48" viewBox="0 0 48 48"><circle cx="24" cy="24" r="17" fill="#e18b45"/><circle cx="18" cy="19" r="3" fill="#fff"/><circle cx="30" cy="19" r="3" fill="#fff"/><path d="M16 29 Q24 36 32 29" fill="none" stroke="#fff" stroke-width="3"/></svg>'
vector = costume("Vector", svg, 48, 48, "svg")
blocks = {
    "flag": block("event_whenflagclicked", "position", top=True),
    "position": block("motion_gotoxy", "reset", {"X": literal(-100), "Y": literal(0)}),
    "reset": block("data_setvariableto", "repeat", {"VALUE": literal(0)}, {"VARIABLE": ["steps", "steps-id"]}),
    "repeat": block("control_repeat", inputs={"TIMES": literal(30), "SUBSTACK": [2, "move"]}),
    "move": block("motion_movesteps", "count", {"STEPS": literal(4)}),
    "count": block("data_changevariableby", "wait", {"VALUE": literal(1)}, {"VARIABLE": ["steps", "steps-id"]}),
    "wait": block("control_wait", inputs={"DURATION": literal(0.05)}),
    "key": block("event_whenkeypressed", "up", fields={"KEY_OPTION": ["space", None]}, top=True),
    "up": block("motion_changeyby", inputs={"DY": literal(20)})
}
stage = {"isStage": True, "name": "Stage", "variables": {}, "lists": {}, "broadcasts": {}, "blocks": {}, "comments": {}, "currentCostume": 0, "costumes": [backdrop], "sounds": [], "volume": 100, "layerOrder": 0, "tempo": 60, "videoTransparency": 50, "videoState": "on", "textToSpeechLanguage": None}
sprite = {"isStage": False, "name": "Arrow", "variables": {"steps-id": ["steps", 0]}, "lists": {}, "broadcasts": {}, "blocks": blocks, "comments": {}, "currentCostume": 0, "costumes": [arrow], "sounds": [], "volume": 100, "layerOrder": 1, "visible": True, "x": -100, "y": 0, "size": 100, "direction": 90, "draggable": False, "rotationStyle": "all around"}
vector_sprite = dict(sprite, name="Vector", variables={}, blocks={}, costumes=[vector], x=90, y=70, layerOrder=2)
project = {"targets": [stage, sprite, vector_sprite], "monitors": [], "extensions": [], "meta": {"semver": "3.0.0", "vm": "javedi-fixture", "agent": "javedi"}}
output = Path(__file__).with_name("native-demo.sb3")
with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
    archive.writestr("project.json", json.dumps(project, ensure_ascii=False))
    for name, data in assets.items():
        archive.writestr(name, data)
print(output)
