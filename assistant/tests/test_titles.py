import pytest

from assistant.llm import LlmUnavailable
from assistant.titles import TitleWriter
from tests.fake_llm import FakeLlm, say


class Unavailable:
    def complete(self, messages, tools):
        raise LlmUnavailable("quota")


def test_the_prompt_names_a_wallet_assistant():
    llm = FakeLlm([say("x")])

    TitleWriter(llm)("q", "a", "en")

    assert "wallet assistant" in llm.requests[0]["messages"][0]["content"]


def test_asks_for_a_short_title_in_the_language_without_tools():
    llm = FakeLlm([say("Số dư các ví")])

    title = TitleWriter(llm)("Các ví của mình còn bao nhiêu tiền?", "Bạn có 2 ví, tổng 1.500.000 ₫.", "vi")

    request = llm.requests[0]
    assert title == "Số dư các ví"
    assert request["tools"] == []
    assert "Vietnamese" in request["messages"][0]["content"]
    assert "Các ví của mình còn bao nhiêu tiền?" in request["messages"][1]["content"]


@pytest.mark.parametrize(
    ("raw", "title"),
    [
        ('"Wallet balances"', "Wallet balances"),
        ("**Ví nhiều tiền nhất.**", "Ví nhiều tiền nhất"),
        ("Title: Ví và số dư", "Ví và số dư"),
        ("  Tổng   số dư \n", "Tổng số dư"),
    ],
)
def test_cleans_the_title(raw, title):
    assert TitleWriter(FakeLlm([say(raw)]))("q", "a", "en") == title


@pytest.mark.parametrize("raw", ["", "   ", "x" * 61, "line one\nline two\nline three"])
def test_unusable_titles_give_none(raw):
    assert TitleWriter(FakeLlm([say(raw)]))("q", "a", "vi") is None


def test_unavailable_model_gives_none():
    assert TitleWriter(Unavailable())("q", "a", "vi") is None
