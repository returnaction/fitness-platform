from pathlib import Path

import yaml
from jsonschema import Draft202012Validator, FormatChecker

HERE = Path(__file__).resolve().parent
GATEWAY = "gateway-v1.yaml"
DOCS = {p.name: yaml.safe_load(p.read_text(encoding="utf-8")) for p in HERE.glob("*.yaml")}


def resolve(node, source):
    """Expand the acyclic contract fragment, keeping OpenAPI 3.1 schema siblings."""
    if isinstance(node, list):
        return [resolve(item, source) for item in node]
    if not isinstance(node, dict):
        return node
    result = {k: resolve(v, source) for k, v in node.items() if k != "$ref"}
    if "$ref" not in node:
        return result
    name, pointer = node["$ref"].split("#/")
    name = Path(name).name if name else source
    target = DOCS[name]
    for part in pointer.split("/"):
        target = target[part.replace("~1", "/").replace("~0", "~")]
    base = resolve(target, name)
    return {"allOf": [base, result]} if result else base


def validator(media):
    return Draft202012Validator(media["schema"], format_checker=FormatChecker())
