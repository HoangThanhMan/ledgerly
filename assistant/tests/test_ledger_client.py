import httpx
import pytest

from assistant.ledger_client import LedgerClient, LedgerError, LedgerUnavailable
from tests.conftest import LEDGER_URL
from tests.factories import problem_json


@pytest.fixture
def client(http):
    return LedgerClient(LEDGER_URL, "tok", http)


def test_list_wallets_sends_the_bearer_token(ledger, client):
    route = ledger.get("/v1/wallets").respond(200, json={"items": [{"id": "w1"}]})

    assert client.list_wallets() == [{"id": "w1"}]
    assert route.calls.last.request.headers["Authorization"] == "Bearer tok"


def test_read_error_raises_ledger_error(ledger, client):
    ledger.get("/v1/wallets").respond(403, json=problem_json(403, "forbidden", "Forbidden", "Not yours"))

    with pytest.raises(LedgerError) as error:
        client.list_wallets()

    assert (error.value.status, error.value.title, error.value.detail) == (403, "Forbidden", "Not yours")


def test_error_without_problem_body_uses_the_reason(ledger, client):
    ledger.get("/v1/wallets").respond(502, text="Bad Gateway")

    with pytest.raises(LedgerError) as error:
        client.list_wallets()

    assert (error.value.status, error.value.title) == (502, "Bad Gateway")


def test_connection_refused_raises_unavailable(ledger, client):
    ledger.get("/v1/wallets").mock(side_effect=httpx.ConnectError("refused"))

    with pytest.raises(LedgerUnavailable):
        client.list_wallets()


def test_the_client_can_only_read():
    public = {name for name in vars(LedgerClient) if not name.startswith("_")}

    assert public == {"list_wallets"}
