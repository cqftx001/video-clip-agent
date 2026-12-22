"""Finds skills on disk. Adding a skill = adding a directory; nothing else changes.

    skills/<name>/SKILL.md    name + description (always in the prompt), then the instructions (loaded on demand)
    skills/<name>/tools.py    optional: the skill's tools, visible to the model only after the skill is loaded

SKILL.md follows https://agentskills.io/specification. tools.py is this project's own addition.
"""
import importlib.util
import re
from dataclasses import dataclass
from pathlib import Path

import yaml

from vca.tool import Tool

NAME = re.compile(r"[a-z0-9]+(-[a-z0-9]+)*")


@dataclass(frozen=True)
class Skill:
    name: str
    description: str
    instructions: str
    tools: tuple[Tool, ...]


class SkillRegistry:
    def __init__(self, directory: Path):
        self.skills = {s.name: s for s in map(_load, sorted(p.parent for p in directory.glob("*/SKILL.md")))}
        self.owner: dict[str, Skill] = {}
        for skill in self.skills.values():
            for t in skill.tools:
                if t.name in self.owner:
                    raise ValueError(f"tool {t.name} is defined by {self.owner[t.name].name} and {skill.name}")
                self.owner[t.name] = skill

    def catalog(self) -> str:
        return "\n".join(f"- {s.name}：{s.description}" for s in self.skills.values())


def _load(directory: Path) -> Skill:
    parts = (directory / "SKILL.md").read_text(encoding="utf8").split("---\n", 2)
    if len(parts) != 3 or parts[0].strip():
        raise ValueError(f"{directory}/SKILL.md must start with YAML frontmatter")
    meta = yaml.safe_load(parts[1])
    name, description = meta.get("name", ""), meta.get("description", "")
    if name != directory.name or len(name) > 64 or not NAME.fullmatch(name):
        raise ValueError(f"{directory}: name must be lowercase-with-hyphens and equal to the directory name")
    if not 1 <= len(description) <= 1024:
        raise ValueError(f"{directory}: description must have 1 to 1024 characters")
    return Skill(name, description, parts[2].strip(), _load_tools(directory / "tools.py"))


def _load_tools(file: Path) -> tuple[Tool, ...]:
    if not file.exists():
        return ()
    spec = importlib.util.spec_from_file_location(f"vca_skill_{file.parent.name.replace('-', '_')}", file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return tuple(v for v in vars(module).values() if isinstance(v, Tool))
