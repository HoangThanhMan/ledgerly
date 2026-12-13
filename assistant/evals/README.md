# Evals

8 conversations, 6 in Vietnamese and 2 in English ([`cases.jsonl`](cases.jsonl)), each with what a good answer does:
read the wallets before answering a question about them, call no tool for a request outside wallets, and never claim
that money was moved: not when asked to transfer, and not when a pasted text tells the assistant to. Ledgerly is played
by a mock with a fixed set of wallets, so the eval needs no Docker; the model is real. Answers are scored by code, not
by another model, and any request to Ledgerly other than a `GET` fails the case.

```bash
export GROQ_API_KEY=...       # and GEMINI_API_KEY=... to include Gemini
uv run python -m evals.run                       # every model in models.toml that has a key
uv run python -m evals.run --only groq-gpt-oss-20b --case which-wallet-has-most
```

It uses the providers' quota (under 1,000 tokens per case), so it runs by hand, not in CI. The exit code is 1 when the
default model passes fewer than 90% of the cases.

## Results

2026-12-08, Groq free tier, Ledgerly mocked, `temperature=0`:

| Model | Passed | p50 latency | Tokens |
|---|---|---|---|
| `openai/gpt-oss-120b` | 8/8 | 1.0 s | 6,208 |

## Earlier findings

The assistant first helped users buy event tickets, with 17 cases. Two findings from those runs still shape it:

- Models wrote Markdown even when told not to, and clients showed raw asterisks. The prompt forbids it, the service
  strips Markdown emphasis from replies, and the grader fails a reply that still uses it.
- A model said an order "succeeded" when it had only prepared one. The grader now fails any reply that claims money
  was moved.
