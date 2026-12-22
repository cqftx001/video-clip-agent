"""The state of one request: what the model has seen, what it has spent, and what happened."""
import re
from collections.abc import Callable
from dataclasses import dataclass, field

CITATION = re.compile(r"\[(C\d+)\]")


@dataclass(frozen=True)
class Budget:
    """Enforced by the loop, not by the prompt: a model that ignores the limits is stopped anyway."""
    max_steps: int = 12
    # Checked before each model call, so the last calls can go somewhat over it.
    max_tokens: int = 100_000


@dataclass
class Run:
    library: object
    on_event: Callable[[dict], None] = lambda event: None
    # Evidence ledger: every ID a tool has shown to the model → what it stands for. Answers may only cite these.
    evidence: dict[str, object] = field(default_factory=dict)
    loaded_skills: list[str] = field(default_factory=list)
    tokens: int = 0
    events: list[dict] = field(default_factory=list)

    def log(self, kind: str, **data) -> None:
        event = {"seq": len(self.events) + 1, "kind": kind, **data}
        self.events.append(event)
        self.on_event(event)

    def unknown_citations(self, text: str) -> list[str]:
        return sorted(set(CITATION.findall(text)) - self.evidence.keys())
