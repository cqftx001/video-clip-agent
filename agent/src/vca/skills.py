"""Finds skills on disk. Adding a skill = adding a directory; nothing else changes.

    skills/<name>/SKILL.md    name + description (seen when a skill is chosen), then the instructions (seen when it runs)
    skills/<name>/tools.py    optional: the skill's tools, seen when it runs

SKILL.md follows https://agentskills.io/specification. This project's own additions are tools.py and the
frontmatter entry `metadata: {requires: other-skill}`, which brings in another skill's instructions and tools.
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
    requires: tuple[str, ...]


class SkillRegistry:
    def __init__(self, directory: Path):
        self.skills = {s.name: s for s in map(_load, sorted(p.parent for p in directory.glob("*/SKILL.md")))}
        owner: dict[str, str] = {}
        for skill in self.skills.values():
            for t in skill.tools:
                if t.name in owner:
                    raise ValueError(f"tool {t.name} is defined by {owner[t.name]} and {skill.name}")
                owner[t.name] = skill.name
            for name in skill.requires:
                if name not in self.skills:
                    raise ValueError(f"{skill.name} requires {name}, which does not exist")

    def with_required(self, name: str) -> list[Skill]:
        """The skill and the ones it names in `requires` (one level, not what those require)."""
        skill = self.skills[name]
        return [skill, *(self.skills[r] for r in skill.requires)]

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
    return Skill(name, description, parts[2].strip(), _load_tools(directory / "tools.py"),
                 tuple((meta.get("metadata") or {}).get("requires", "").split()))


def _load_tools(file: Path) -> tuple[Tool, ...]:
    if not file.exists():
        return ()
    spec = importlib.util.spec_from_file_location(f"vca_skill_{file.parent.name.replace('-', '_')}", file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return tuple(v for v in vars(module).values() if isinstance(v, Tool))
