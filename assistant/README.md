# Assistant

A chat assistant that answers Ledgerly users' questions about their wallets: what a wallet holds, which holds the
most, the total. It can only read, with the user's own token: no tool moves money. See the main
[README](../README.md#assistant).

## Run it

```bash
cp .env.example .env          # set LLM_API_KEY
uv run --env-file .env assistant   # http://localhost:8090, next to ledger-app on :8080
```

`POST /assistant/chat` takes `{"conversationId": null, "message": "..."}` with the user's
`Authorization: Bearer <token>`, and returns the reply.
`GET /assistant/conversations` lists the caller's conversations, and `GET /assistant/conversations/{id}` returns one
with its messages. `PATCH /assistant/conversations/{id}`
renames one (`{"title": "..."}`, at most 60 characters) and `DELETE` deletes it. A new conversation is named
by the model from its first question and answer (one short extra request); a name the user gave is never replaced. Chat takes `"language": "vi"`
or `"en"`. Every request is checked with ledger-app first, using the caller's own token.

Conversations are kept for 30 days in a SQLite file (`ASSISTANT_DB_PATH`); only the last ten turns of a
conversation are sent to the model.

## Choosing a model

Any OpenAI-compatible chat completions API works. Set three variables:

| Provider | `LLM_BASE_URL` | `LLM_MODEL` (example) | Notes |
|---|---|---|---|
| Groq (default) | `https://api.groq.com/openai/v1` | `openai/gpt-oss-120b` | Free tier, no card |
| Gemini | `https://generativelanguage.googleapis.com/v1beta/openai/` | a Gemini Flash model | Free tier |
| Ollama | `http://localhost:11434/v1` | a local model with tool calling | Runs offline. Set `LLM_TIMEOUT_SECONDS` higher: a 7B model on a 4 GB laptop GPU took minutes per answer |
| Azure OpenAI | your deployment's `/openai/v1` URL | your deployment | Paid |

[`evals`](evals) compares models on the same cases; pick the default from its numbers.

## Tests

```bash
uv run pytest -q                                   # no network: a scripted model and a mocked Ledgerly
uv run ruff check . && uv run ruff format --check .
```

## Use the tools from an MCP host

The same tool is available as an MCP server over stdio, for any MCP host (a desktop chat app, an IDE). The host
brings its own model; the server needs only a Ledgerly access token.

```json
{
  "mcpServers": {
    "ledgerly": {
      "command": "uv",
      "args": ["run", "--directory", "/path/to/ledgerly/assistant", "assistant-mcp"],
      "env": {
        "LEDGERLY_API_URL": "http://localhost:8080",
        "LEDGERLY_TOKEN": "<accessToken from POST /v1/auth/login>"
      }
    }
  }
}
```

Its one tool, `list_wallets`, is marked read-only.
