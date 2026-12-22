import pytest

from vca.skills import SkillRegistry

TOOLS = '''
from pydantic import BaseModel
from vca.tool import tool

class Args(BaseModel):
    n: int

@tool
async def double(args: Args, run) -> str:
    """Doubles n."""
    return str(args.n * 2)
'''


def add(root, name, frontmatter=None, tools=None):
    (root / name).mkdir()
    (root / name / "SKILL.md").write_text(f"---\n{frontmatter or f'name: {name}{chr(10)}description: 用来{name}'}\n---\n做法")
    if tools:
        (root / name / "tools.py").write_text(tools)


async def test_a_new_directory_is_a_new_skill(tmp_path):
    add(tmp_path, "text-only")
    add(tmp_path, "with-tools", tools=TOOLS)
    registry = SkillRegistry(tmp_path)
    assert registry.catalog() == "- text-only：用来text-only\n- with-tools：用来with-tools"
    double = registry.skills["with-tools"].tools[0]
    assert double.schema()["function"]["parameters"]["required"] == ["n"]
    assert await double.call('{"n": 4}', None) == "8"


@pytest.mark.parametrize("frontmatter", ["name: other\ndescription: x", "name: my-skill\ndescription: ''"])
def test_a_broken_skill_fails_at_startup(tmp_path, frontmatter):
    add(tmp_path, "my-skill", frontmatter)
    with pytest.raises(ValueError):
        SkillRegistry(tmp_path)


def test_two_skills_cannot_define_the_same_tool(tmp_path):
    add(tmp_path, "a", tools=TOOLS)
    add(tmp_path, "b", tools=TOOLS)
    with pytest.raises(ValueError, match="double"):
        SkillRegistry(tmp_path)


def test_a_required_skill_must_exist(tmp_path):
    add(tmp_path, "my-skill", "name: my-skill\ndescription: x\nmetadata:\n  requires: missing")
    with pytest.raises(ValueError, match="missing"):
        SkillRegistry(tmp_path)
