import json

import pytest

from assistant.ledger_client import LedgerClient
from assistant.tools import TOOLS, ListWalletsArgs, ToolBox, ToolError
from tests.conftest import LEDGER_URL
from tests.factories import wallet_json


@pytest.fixture
def toolbox(http):
    return ToolBox(LedgerClient(LEDGER_URL, "tok", http))


def test_only_wallet_tools_are_offered():
    assert [t["function"]["name"] for t in TOOLS] == ["list_wallets"]


def test_list_wallets_returns_integer_balances(ledger, toolbox):
    wallet = wallet_json(750_000)
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet]})

    assert toolbox.run("list_wallets", "{}") == {"wallets": [{"id": wallet["id"], "balance": 750_000}]}


def test_empty_arguments_are_accepted(ledger, toolbox):
    ledger.get("/v1/wallets").respond(200, json={"items": []})

    assert toolbox.run("list_wallets", "") == {"wallets": []}


def test_bad_json_raises_tool_error(toolbox):
    with pytest.raises(ToolError, match="Invalid arguments"):
        toolbox.run("list_wallets", "{oops")


def test_unexpected_argument_raises_tool_error(toolbox):
    with pytest.raises(ToolError, match="amount"):
        toolbox.run("list_wallets", json.dumps({"amount": 500_000}))


@pytest.mark.parametrize("name", ["transfer_money", "propose_purchase", "search_events"])
def test_unknown_tool_raises_tool_error(toolbox, name):
    with pytest.raises(ToolError, match="Unknown tool"):
        toolbox.run(name, "{}")


def test_tool_schema_comes_from_its_model():
    assert TOOLS[0]["type"] == "function"
    assert TOOLS[0]["function"]["parameters"] == ListWalletsArgs.model_json_schema()
