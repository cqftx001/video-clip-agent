"""What one request has seen and spent so far. The graph keeps it in its state; tools and the loop work on it."""
import re
from collections.abc import Callable
from dataclasses import dataclass, field

CITATION = re.compile(r"\[(C\d+)\]")


@dataclass(frozen=True)
class Budget:
    """Enforced by code, not by the prompt: a model that ignores the limits is stopped anyway."""
    max_steps: int = 12         # model calls in one execution
    # For the whole request, input and output together, because that is how Bailian counts the free quota.
    # Checked before each model call, so the last calls can go somewhat over it.
    max_tokens: int = 100_000
    max_redos: int = 2


@dataclass
class Run:
    library: object
    log: Callable[..., None] = lambda kind, **data: None
    # Evidence ledger: every ID a tool has shown to the model → what it stands for. Answers may only cite these.
    evidence: dict[str, object] = field(default_factory=dict)
    tokens: int = 0
