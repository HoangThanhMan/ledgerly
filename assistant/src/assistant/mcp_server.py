"""The assistant's tools as an MCP server, for MCP hosts such as desktop chat apps.

The host brings its own model. The one tool only reads the user's wallets: nothing here can move money.
"""

import json
import os

import httpx
from mcp.server import MCPServer
from mcp.server.mcpserver.exceptions import ToolError as McpToolError
from mcp.types import ToolAnnotations

from assistant.ledger_client import LedgerClient, LedgerError
from assistant.tools import ToolBox, ToolError

READ_ONLY = ToolAnnotations(read_only_hint=True, open_world_hint=False)


def build_server(ledger: LedgerClient) -> MCPServer:
    server = MCPServer("ledgerly", instructions="Read the user's Ledgerly wallets and balances. Amounts are in VND.")

    def run(name: str, args: dict) -> dict:
        try:
            return ToolBox(ledger).run(name, json.dumps(args))
        except (ToolError, LedgerError) as error:
            raise McpToolError(str(error)) from error

    @server.tool(annotations=READ_ONLY)
    def list_wallets() -> dict:
        """List the user's wallets and their balances in VND."""
        return run("list_wallets", {})

    return server


def main() -> None:
    token = os.environ.get("LEDGERLY_TOKEN", "")
    if not token:
        raise SystemExit("Set LEDGERLY_TOKEN to an access token from POST /v1/auth/login.")
    ledger = LedgerClient(os.environ.get("LEDGERLY_API_URL", "http://localhost:8080"), token, httpx.Client(timeout=10))
    build_server(ledger).run("stdio")
