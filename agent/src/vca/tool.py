"""A tool is an async function `(args, run) -> str` whose args are a Pydantic model.

The model gives both the JSON schema that the LLM sees and the validation of what the LLM sends back.
"""
import inspect
from collections.abc import Awaitable, Callable
from dataclasses import dataclass

from pydantic import BaseModel, ValidationError


@dataclass(frozen=True)
class Tool:
    name: str
    description: str
    args: type[BaseModel]
    function: Callable[..., Awaitable[str]]

    def schema(self) -> dict:
        return {"type": "function", "function": {
            "name": self.name, "description": self.description, "parameters": self.args.model_json_schema()}}

    async def call(self, raw_args: str, run) -> str:
        """Errors come back as text, so the model can correct itself and one bad call never ends the run."""
        try:
            args = self.args.model_validate_json(raw_args or "{}")
        except ValidationError as e:
            problems = "；".join(f"{'.'.join(map(str, p['loc'])) or '参数'}: {p['msg']}" for p in e.errors())
            return f"参数不对：{problems}"
        try:
            return await self.function(args, run)
        except Exception as e:
            return f"工具执行失败：{type(e).__name__}: {e}"


def tool(function) -> Tool:
    """Decorator. The docstring is the description the model reads; the first parameter's type is the schema."""
    args = next(iter(inspect.signature(function, eval_str=True).parameters.values())).annotation
    return Tool(function.__name__, inspect.getdoc(function) or "", args, function)
