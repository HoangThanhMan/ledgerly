"""JSON in the shapes the Ledgerly API returns. Amounts are strings of VND, as on the wire."""

import base64
import json
import uuid


def wallet_json(balance=1_000_000, wallet_id=None):
    return {
        "id": wallet_id or str(uuid.uuid4()),
        "currency": "VND",
        "balance": str(balance),
        "createdAt": "2026-11-01T00:00:00Z",
    }


def problem_json(status, slug, title, detail=None):
    body = {"type": f"https://ledgerly.dev/problems/{slug}", "title": title, "status": status}
    if detail:
        body["detail"] = detail
    return body


def token_for(sub):
    def part(data):
        return base64.urlsafe_b64encode(json.dumps(data).encode()).rstrip(b"=").decode()

    return f"{part({'alg': 'HS256'})}.{part({'sub': sub})}.signature"
