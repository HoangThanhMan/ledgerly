import asyncio
import json

import pytest
from mcp.server.mcpserver.exceptions import ToolError as McpToolError

from assistant.ledger_client import LedgerClient
from assistant.mcp_server import build_server
from tests.conftest import LEDGER_URL
from tests.factories import problem_json, wallet_json


@pytest.fixture
def server(http):
    return build_server(LedgerClient(LEDGER_URL, "tok", http))


def call(server, name, **args):
    result = asyncio.run(server.call_tool(name, args))
    return json.loads(result.content[0].text)


def test_lists_one_read_only_tool(server):
    tools = asyncio.run(server.list_tools())

    assert [tool.name for tool in tools] == ["list_wallets"]
    assert tools[0].annotations.read_only_hint is True


def test_list_wallets_returns_balances(ledger, server):
    wallet = wallet_json(750_000)
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet]})

    assert call(server, "list_wallets") == {"wallets": [{"id": wallet["id"], "balance": 750_000}]}


def test_ledger_errors_reach_the_host(ledger, server):
    ledger.get("/v1/wallets").respond(401, json=problem_json(401, "unauthenticated", "Unauthenticated"))

    with pytest.raises(McpToolError, match="Unauthenticated"):
        call(server, "list_wallets")
