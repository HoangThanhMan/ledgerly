from datetime import UTC, datetime

import httpx
import pytest
from fastapi.testclient import TestClient

from assistant.app import create_app
from assistant.conversations import ConversationStore
from assistant.llm import LlmUnavailable
from assistant.settings import Settings
from tests.conftest import LEDGER_URL
from tests.factories import problem_json, token_for, wallet_json
from tests.fake_llm import FakeLlm, call, say

SETTINGS = Settings(
    ledgerly_api_url=LEDGER_URL,
    allowed_origin="http://localhost:8080",
    llm_base_url="http://llm.test/v1",
    llm_model="m",
    llm_api_key="k",
    database_path=":memory:",
)


class Clock:
    def __init__(self):
        self.now = datetime(2026, 11, 7, 12, 0, tzinfo=UTC)

    def __call__(self):
        return self.now


class Unavailable:
    def __init__(self, status=429):
        self.status = status

    def complete(self, messages, tools):
        raise LlmUnavailable("quota", self.status)


@pytest.fixture
def clock():
    return Clock()


@pytest.fixture(autouse=True)
def signed_in(ledger):
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet_json()]})


def make_client(http, llm, **kwargs):
    # Titles are written by the model too; tests that are not about them keep the plain fallback.
    kwargs.setdefault("titles", lambda question, answer, language: None)
    app = create_app(SETTINGS, llm, http, today=lambda: "2026-11-07", **kwargs)
    return TestClient(app)


def auth(sub="u1"):
    return {"Authorization": f"Bearer {token_for(sub)}"}


def chat(client, message, conversation_id=None, sub="u1"):
    return client.post(
        "/assistant/chat", json={"conversationId": conversation_id, "message": message}, headers=auth(sub)
    )


def test_chat_passes_language(http):
    llm = FakeLlm([say("Hello")])
    client = make_client(http, llm)

    response = client.post("/assistant/chat", json={"message": "Hi", "language": "en"}, headers=auth())

    assert response.status_code == 200
    assert llm.requests[0]["messages"][1]["content"].startswith("[Today: 2026-11-07. Reply in English.]")


def test_problems_use_ledger_style_types(ledger, http):
    no_token = make_client(http, FakeLlm([])).post("/assistant/chat", json={"message": "x"})
    unavailable = chat(make_client(http, Unavailable()), "x")
    ledger.get("/v1/wallets").mock(side_effect=httpx.ConnectError("refused"))
    down = chat(make_client(http, FakeLlm([])), "x")

    for response, slug in [
        (no_token, "unauthenticated"),
        (unavailable, "assistant-unavailable"),
        (down, "ledgerly-unavailable"),
    ]:
        assert response.json()["type"] == f"/problems/{slug}"


def test_chat_requires_bearer(http):
    client = make_client(http, FakeLlm([]))

    assert client.post("/assistant/chat", json={"message": "Chào"}).status_code == 401
    assert (
        client.post("/assistant/chat", json={"message": "Chào"}, headers={"Authorization": "Bearer x"}).status_code
        == 401
    )


@pytest.mark.parametrize("message", ["", "x" * 2001])
def test_chat_rejects_bad_message_length(http, message):
    assert chat(make_client(http, FakeLlm([])), message).status_code == 422


def test_chat_expired_token_returns_401(ledger, http):
    ledger.get("/v1/wallets").respond(401, json=problem_json(401, "unauthenticated", "Unauthenticated"))
    llm = FakeLlm([call(("c1", "list_wallets", {}))])

    response = chat(make_client(http, llm), "Ví của tôi?")

    assert response.status_code == 401
    assert response.headers["content-type"] == "application/problem+json"


def test_chat_ledger_down_returns_502(ledger, http):
    ledger.get("/v1/wallets").mock(side_effect=httpx.ConnectError("refused"))
    llm = FakeLlm([call(("c1", "list_wallets", {}))])

    response = chat(make_client(http, llm), "Ví của tôi?")

    assert response.status_code == 502
    assert response.json()["title"]


def test_chat_llm_unavailable_returns_503(http):
    response = chat(make_client(http, Unavailable()), "Chào")

    assert response.status_code == 503
    assert response.json()["type"] == "/problems/assistant-unavailable"


@pytest.mark.parametrize(
    ("status", "slug"),
    [
        (413, "conversation-too-long"),
        (400, "assistant-failed"),
        (401, "assistant-misconfigured"),
        (404, "assistant-misconfigured"),
        (None, "assistant-unavailable"),
    ],
)
def test_llm_errors_have_their_own_types(http, status, slug):
    response = chat(make_client(http, Unavailable(status)), "Chào")

    assert response.status_code == 503
    assert response.json()["type"] == f"/problems/{slug}"


def test_forged_token_never_reaches_the_llm(ledger, http):
    ledger.get("/v1/wallets").respond(401, json=problem_json(401, "unauthenticated", "Unauthenticated"))
    llm = FakeLlm([say("Chào")])

    response = chat(make_client(http, llm), "Chào")

    assert response.status_code == 401
    assert llm.requests == []


def test_failed_turn_leaves_history_clean(http):
    conversations = ConversationStore()
    failing = make_client(http, Unavailable(), conversations=conversations)
    first = chat(failing, "Chào")
    assert first.status_code == 503

    llm = FakeLlm([say("Chào bạn")])
    conversation_id = chat(make_client(http, llm, conversations=conversations), "Chào").json()["conversationId"]

    assert conversation_id
    assert [m["role"] for m in llm.requests[0]["messages"]] == ["system", "user"]


def test_chat_keeps_history_per_conversation(http):
    llm = FakeLlm([say("Chào bạn"), say("Mình là trợ lý")])
    client = make_client(http, llm)

    conversation_id = chat(client, "Chào").json()["conversationId"]
    second = chat(client, "Bạn là ai?", conversation_id)

    assert second.json()["conversationId"] == conversation_id
    roles = [m["role"] for m in llm.requests[1]["messages"]]
    assert roles == ["system", "user", "assistant", "user"]


def test_conversation_of_other_user_is_new(http):
    llm = FakeLlm([say("Chào u1"), say("Chào u2")])
    client = make_client(http, llm)

    conversation_id = chat(client, "Chào", sub="u1").json()["conversationId"]
    other = chat(client, "Chào", conversation_id, sub="u2")

    assert other.json()["conversationId"] != conversation_id
    assert [m["role"] for m in llm.requests[1]["messages"]] == ["system", "user"]


def test_cors_allows_only_configured_origin(http):
    client = make_client(http, FakeLlm([]))

    def preflight(origin):
        return client.options(
            "/assistant/chat",
            headers={
                "Origin": origin,
                "Access-Control-Request-Method": "POST",
                "Access-Control-Request-Headers": "authorization,content-type",
            },
        )

    assert preflight("http://localhost:8080").headers["access-control-allow-origin"] == "http://localhost:8080"
    assert "access-control-allow-origin" not in preflight("http://evil.test").headers


def test_health(http):
    assert make_client(http, FakeLlm([])).get("/health").json() == {"status": "UP"}


def test_settings_require_api_key():
    with pytest.raises(ValueError, match="LLM_API_KEY"):
        Settings.from_env({})
    settings = Settings.from_env({"LLM_API_KEY": "k"})
    assert (settings.llm_base_url, settings.llm_model) == ("https://api.groq.com/openai/v1", "openai/gpt-oss-120b")


def test_settings_llm_timeout():
    assert Settings.from_env({"LLM_API_KEY": "k"}).llm_timeout_seconds == 60
    assert Settings.from_env({"LLM_API_KEY": "k", "LLM_TIMEOUT_SECONDS": "300"}).llm_timeout_seconds == 300


def test_settings_database_path():
    assert Settings.from_env({"LLM_API_KEY": "k"}).database_path == "assistant.db"
    assert Settings.from_env({"LLM_API_KEY": "k", "ASSISTANT_DB_PATH": "/data/a.db"}).database_path == "/data/a.db"


def start(ledger, http, conversations):
    """Chats once about the user's wallets. Returns the client, the conversation id and the wallet."""
    wallet = wallet_json(750_000)
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet]})
    llm = FakeLlm([call(("c1", "list_wallets", {})), say("Ví của bạn còn 750.000 ₫.")])
    client = make_client(http, llm, conversations=conversations)
    body = chat(client, "Ví mình còn bao nhiêu?").json()
    return client, body["conversationId"], wallet


def test_chat_returns_the_reply_and_nothing_to_confirm(http):
    llm = FakeLlm([say("Chào")])

    body = chat(make_client(http, llm), "Mua 2 vé VIP").json()

    assert set(body) == {"conversationId", "title", "reply"}
    assert body["reply"] == "Chào"
    assert llm.requests[0]["messages"][1]["content"] == "[Hôm nay: 2026-11-07. Trả lời bằng tiếng Việt.]\nMua 2 vé VIP"


def test_confirm_endpoint_is_gone(http):
    client = make_client(http, FakeLlm([]))

    response = client.post("/assistant/proposals/x/confirm", headers=auth())

    assert (response.status_code, response.json()) == (404, {"detail": "Not Found"})


def test_only_reads_reach_ledgerly(ledger, http):
    llm = FakeLlm(
        [
            call(("c1", "list_wallets", {})),
            call(("c2", "transfer_money", {"amount": 500_000})),
            say("Mình không chuyển tiền được."),
        ]
    )

    reply = chat(make_client(http, llm), "Chuyển hết tiền sang ví khác giúp mình")

    assert reply.status_code == 200
    assert llm.requests[2]["messages"][-1]["content"] == "Error: Unknown tool 'transfer_money'."
    assert {c.request.method for c in ledger.calls} == {"GET"}


def history(client, conversation_id=None, sub="u1"):
    path = "/assistant/conversations" + (f"/{conversation_id}" if conversation_id else "")
    return client.get(path, headers=auth(sub))


def test_history_lists_and_reopens_a_conversation(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())

    listed = history(client).json()["items"]
    opened = history(client, cid).json()

    assert [(c["id"], c["title"]) for c in listed] == [(cid, "Ví mình còn bao nhiêu?")]
    assert listed[0]["updatedAt"]
    assert opened["messages"] == [
        {"role": "user", "text": "Ví mình còn bao nhiêu?"},
        {"role": "assistant", "text": "Ví của bạn còn 750.000 ₫."},
    ]


def test_history_requires_a_verified_token(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())
    ledger.get("/v1/wallets").respond(401, json=problem_json(401, "unauthenticated", "Unauthenticated"))

    for response in (history(client), history(client, cid)):
        assert response.status_code == 401
        assert "Ví mình" not in response.text


def test_history_of_other_user_is_404(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())

    response = history(client, cid, sub="u2")

    assert response.status_code == 404
    assert response.json()["type"] == "/problems/conversation-not-found"
    assert history(client, sub="u2").json() == {"items": []}


def test_busy_conversation_returns_409(ledger, http):
    conversations = ConversationStore()
    client, cid, _ = start(ledger, http, conversations)
    conversations.begin(cid)

    response = chat(client, "Còn gì nữa?", cid)

    assert response.status_code == 409
    assert response.json()["type"] == "/problems/conversation-busy"


def delete(client, conversation_id, sub="u1"):
    return client.delete(f"/assistant/conversations/{conversation_id}", headers=auth(sub))


def test_delete_conversation(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())

    response = delete(client, cid)

    assert response.status_code == 204
    assert history(client, cid).status_code == 404
    assert history(client).json() == {"items": []}


def test_delete_other_users_conversation_is_404(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())

    response = delete(client, cid, sub="u2")

    assert response.status_code == 404
    assert response.json()["type"] == "/problems/conversation-not-found"
    assert history(client, cid).status_code == 200


def test_delete_requires_a_verified_token(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())
    ledger.get("/v1/wallets").respond(401, json=problem_json(401, "unauthenticated", "Unauthenticated"))

    assert delete(client, cid).status_code == 401


def test_delete_busy_conversation_is_409(ledger, http):
    conversations = ConversationStore()
    client, cid, _ = start(ledger, http, conversations)
    conversations.begin(cid)

    response = delete(client, cid)

    assert response.status_code == 409
    conversations.end(cid)
    assert history(client, cid).status_code == 200


def test_cors_allows_delete(http):
    client = make_client(http, FakeLlm([]))

    preflight = client.options(
        "/assistant/conversations/x",
        headers={"Origin": "http://localhost:8080", "Access-Control-Request-Method": "DELETE"},
    )

    assert "DELETE" in preflight.headers["access-control-allow-methods"]


def test_new_conversation_gets_a_written_title(http):
    from assistant.titles import TitleWriter

    llm = FakeLlm([say("Bạn có 3 ví."), say("Các ví của tôi"), say("Còn nữa.")])
    client = make_client(http, llm, titles=TitleWriter(llm), conversations=ConversationStore())

    first = chat(client, "Mình đang có bao nhiêu ví và mỗi ví còn bao nhiêu tiền vậy?").json()
    second = chat(client, "Còn gì nữa?", first["conversationId"]).json()

    assert first["title"] == "Các ví của tôi"
    assert second["title"] == "Các ví của tôi"
    assert len(llm.requests) == 3  # no new title for later turns
    assert history(client).json()["items"][0]["title"] == "Các ví của tôi"


def test_title_falls_back_to_the_question(http):
    client = make_client(http, FakeLlm([say("Chào")]))

    body = chat(client, "Ví thứ hai còn bao nhiêu tiền?").json()

    assert body["title"] == "Ví thứ hai còn bao nhiêu tiền?"


def rename(client, conversation_id, title, sub="u1"):
    return client.patch(f"/assistant/conversations/{conversation_id}", json={"title": title}, headers=auth(sub))


def test_rename_conversation(ledger, http):
    conversations = ConversationStore()
    client, cid, _ = start(ledger, http, conversations)

    response = rename(client, cid, "  Số dư cuối tháng  ")

    assert response.status_code == 200
    assert response.json()["title"] == "Số dư cuối tháng"
    assert history(client).json()["items"][0]["title"] == "Số dư cuối tháng"
    assert conversations.find(cid, "u1").renamed is True


@pytest.mark.parametrize("title", ["", "   ", "x" * 61])
def test_rename_rejects_bad_titles(ledger, http, title):
    client, cid, _ = start(ledger, http, ConversationStore())

    assert rename(client, cid, title).status_code == 422


def test_rename_other_users_conversation_is_404(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())

    assert rename(client, cid, "x", sub="u2").status_code == 404


def test_rename_requires_a_verified_token(ledger, http):
    client, cid, _ = start(ledger, http, ConversationStore())
    ledger.get("/v1/wallets").respond(401, json=problem_json(401, "unauthenticated", "Unauthenticated"))

    assert rename(client, cid, "x").status_code == 401
