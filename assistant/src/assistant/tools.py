"""The tools the model may call. They only read: no tool moves money or changes anything in Ledgerly."""

from pydantic import BaseModel, ConfigDict, ValidationError

from assistant.ledger_client import LedgerClient


class ToolError(Exception):
    """A problem the model should read and can fix, such as an unknown tool or a wrong argument."""


class _Args(BaseModel):
    model_config = ConfigDict(extra="forbid")


class ListWalletsArgs(_Args):
    pass


_SPECS = [
    ("list_wallets", ListWalletsArgs, "List the user's wallets and their balances in VND."),
]

TOOLS: list[dict] = [
    {
        "type": "function",
        "function": {"name": name, "description": description, "parameters": model.model_json_schema()},
    }
    for name, model, description in _SPECS
]

_MODELS = {name: model for name, model, _ in _SPECS}


class ToolBox:
    """Runs tools for one user, through Ledgerly's API with that user's own token."""

    def __init__(self, ledger: LedgerClient):
        self._ledger = ledger

    def run(self, name: str, arguments: str) -> dict:
        model = _MODELS.get(name)
        if model is None:
            raise ToolError(f"Unknown tool {name!r}.")
        try:
            args = model.model_validate_json(arguments or "{}")
        except ValidationError as error:
            raise ToolError("Invalid arguments: " + _describe(error)) from error
        return getattr(self, "_" + name)(args)

    def _list_wallets(self, args: ListWalletsArgs) -> dict:
        return {"wallets": [{"id": w["id"], "balance": int(w["balance"])} for w in self._ledger.list_wallets()]}


def _describe(error: ValidationError) -> str:
    return "; ".join(f"{'.'.join(map(str, e['loc'])) or 'arguments'}: {e['msg']}" for e in error.errors())
