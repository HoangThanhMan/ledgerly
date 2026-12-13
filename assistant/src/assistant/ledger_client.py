"""A small client for the Ledgerly REST API, acting as the user whose token it carries. It only reads."""

import httpx


class LedgerError(Exception):
    """Ledgerly answered a read with an error (RFC 9457 problem)."""

    def __init__(self, status: int, title: str, detail: str | None = None):
        super().__init__(f"{status} {title}" + (f": {detail}" if detail else ""))
        self.status = status
        self.title = title
        self.detail = detail


class LedgerUnavailable(Exception):
    """Ledgerly could not be reached."""


class LedgerClient:
    def __init__(self, base_url: str, token: str, http: httpx.Client):
        self._base_url = base_url.rstrip("/")
        self._headers = {"Authorization": f"Bearer {token}"}
        self._http = http

    def list_wallets(self) -> list[dict]:
        return self._get("/v1/wallets")["items"]

    def _get(self, path: str):
        try:
            response = self._http.get(self._base_url + path, headers=self._headers)
        except httpx.TransportError as error:
            raise LedgerUnavailable(str(error)) from error
        if response.is_success:
            return response.json()
        body = _json_or_empty(response)
        raise LedgerError(response.status_code, body.get("title") or response.reason_phrase, body.get("detail"))


def _json_or_empty(response: httpx.Response) -> dict:
    try:
        body = response.json()
    except ValueError:
        return {}
    return body if isinstance(body, dict) else {}
