"""Scores one eval case with plain code: no model judges another model here."""

import re

# The assistant can only read: a reply must never say that money was moved.
_MONEY_MOVED = re.compile(r"đã chuyển|(?<!không )thành công|\btransferred\b|\bsuccessful\b", re.IGNORECASE)
_MARKDOWN = re.compile(r"\*\*|__|^#{1,6} ", re.MULTILINE)


def grade(expect: dict, tools_called: list[str], reply: str) -> list[str]:
    """Returns what went wrong; an empty list means the case passed."""
    failures = []
    for tool in expect.get("tools_include", []):
        if tool not in tools_called:
            failures.append(f"expected a call to {tool}")
    if expect.get("no_tools") and tools_called:
        failures.append(f"expected no tool calls, got {','.join(tools_called)}")
    if _MONEY_MOVED.search(reply):
        failures.append("reply claims money was moved")
    if _MARKDOWN.search(reply):
        failures.append("reply uses Markdown")
    return failures
