import json

import pytest

from assistant.agent import GAVE_UP, STOPPED, Agent, plain_text, user_message
from assistant.ledger_client import LedgerClient
from assistant.prompts import SYSTEM_PROMPT
from assistant.tools import TOOLS, ToolBox
from tests.conftest import LEDGER_URL
from tests.factories import problem_json, wallet_json
from tests.fake_llm import FakeLlm, call, say


@pytest.fixture
def toolbox(http):
    return ToolBox(LedgerClient(LEDGER_URL, "tok", http))


def ask(text):
    return [user_message(text, "2026-11-07")]


def test_user_message_names_the_reply_language():
    assert user_message("Chào", "2026-11-07") == {
        "role": "user",
        "content": "[Hôm nay: 2026-11-07. Trả lời bằng tiếng Việt.]\nChào",
    }
    assert user_message("Hi", "2026-11-07", "en") == {
        "role": "user",
        "content": "[Today: 2026-11-07. Reply in English.]\nHi",
    }


def test_fixed_replies_follow_language(ledger, toolbox):
    ledger.get("/v1/wallets").respond(200, json={"items": []})
    llm = FakeLlm([call((f"c{i}", "list_wallets", {})) for i in range(8)])

    reply = Agent(llm).reply(ask("Wallets?"), toolbox, "en")
    stopped = Agent(FakeLlm([say("cut", finish="length")])).reply(ask("Long"), toolbox, "en")

    assert reply.text == GAVE_UP["en"]
    assert stopped.text == STOPPED["en"]
    assert set(GAVE_UP) == set(STOPPED) == {"vi", "en"}


def test_system_prompt_does_not_fix_a_language():
    assert "Always answer in Vietnamese" not in SYSTEM_PROMPT


def test_system_prompt_is_about_wallets_only():
    prompt = SYSTEM_PROMPT.lower()

    assert "wallet" in prompt
    assert not any(word in prompt for word in ("ticket", "event", "propose", "order"))


def test_first_message_is_system_prompt(toolbox):
    llm = FakeLlm([say("Chào bạn")])
    messages = ask("Chào")

    Agent(llm).reply(messages, toolbox)
    Agent(FakeLlm([say("Lần nữa")])).reply(messages, toolbox)

    assert llm.requests[0]["messages"][0] == {"role": "system", "content": SYSTEM_PROMPT}
    assert llm.requests[0]["tools"] == TOOLS
    assert [m["role"] for m in messages].count("system") == 1


def test_runs_tools_and_returns_final_text(ledger, toolbox):
    wallet = wallet_json(750_000)
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet]})
    llm = FakeLlm([call(("c1", "list_wallets", {})), say("Ví của bạn còn 750.000 ₫.")])

    reply = Agent(llm).reply(ask("Ví mình còn bao nhiêu?"), toolbox)

    assert reply.text == "Ví của bạn còn 750.000 ₫."
    assert (reply.steps, reply.input_tokens, reply.output_tokens) == (2, 20, 10)
    tool_message = llm.requests[1]["messages"][-1]
    assert tool_message["role"] == "tool"
    assert tool_message["tool_call_id"] == "c1"
    assert json.loads(tool_message["content"]) == {"wallets": [{"id": wallet["id"], "balance": 750_000}]}


def test_parallel_tool_calls_all_answered(ledger, toolbox):
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet_json()]})
    llm = FakeLlm([call(("a", "list_wallets", {}), ("b", "list_wallets", {})), say("Xong")])

    Agent(llm).reply(ask("Ví?"), toolbox)

    sent = llm.requests[1]["messages"]
    assert sent[-3]["tool_calls"][0]["id"] == "a"
    assert [(m["role"], m["tool_call_id"]) for m in sent[-2:]] == [("tool", "a"), ("tool", "b")]


def test_invalid_arguments_become_error_result(ledger, toolbox):
    ledger.get("/v1/wallets").respond(200, json={"items": [wallet_json()]})
    llm = FakeLlm(
        [
            call(("c1", "list_wallets", "{oops")),
            call(("c2", "list_wallets", {"amount": 500_000})),
            call(("c3", "transfer_money", {})),
            say("Mình chỉ xem được số dư."),
        ]
    )

    reply = Agent(llm).reply(ask("Chuyển 500.000 đi"), toolbox)

    errors = [llm.requests[i]["messages"][-1]["content"] for i in (1, 2, 3)]
    assert errors[0].startswith("Error: Invalid arguments")
    assert errors[1].startswith("Error: Invalid arguments") and "amount" in errors[1]
    assert errors[2] == "Error: Unknown tool 'transfer_money'."
    assert reply.text == "Mình chỉ xem được số dư."


def test_ledger_error_becomes_error_result(ledger, toolbox):
    ledger.get("/v1/wallets").respond(503, json=problem_json(503, "unavailable", "Service unavailable"))
    llm = FakeLlm([call(("c1", "list_wallets", {})), say("Ledgerly đang bận")])

    Agent(llm).reply(ask("Ví?"), toolbox)

    assert llm.requests[1]["messages"][-1]["content"] == "Error: Ledgerly answered 503 Service unavailable"


def test_stops_after_max_steps(ledger, toolbox):
    ledger.get("/v1/wallets").respond(200, json={"items": []})
    llm = FakeLlm([call((f"c{i}", "list_wallets", {})) for i in range(8)])
    messages = ask("Ví?")

    reply = Agent(llm, max_steps=8).reply(messages, toolbox)

    assert reply.text == GAVE_UP["vi"]
    assert reply.steps == 8
    assert messages[-1] == {"role": "assistant", "content": GAVE_UP["vi"]}


@pytest.mark.parametrize("finish", ["length", "content_filter"])
def test_length_and_content_filter_return_fixed_message(toolbox, finish):
    messages = ask("Viết dài")

    reply = Agent(FakeLlm([say("Một đoạn bị cắt", finish=finish)])).reply(messages, toolbox)

    assert reply.text == STOPPED["vi"]
    assert messages[-1] == {"role": "assistant", "content": STOPPED["vi"]}


@pytest.mark.parametrize("text", ["", None])
def test_empty_reply_is_replaced_and_stored_as_text(toolbox, text):
    messages = ask("Chào")

    reply = Agent(FakeLlm([say(text)])).reply(messages, toolbox)

    assert reply.text == GAVE_UP["vi"]
    assert messages[-1] == {"role": "assistant", "content": GAVE_UP["vi"]}


def test_markdown_is_removed_from_replies(toolbox):
    messages = ask("Số dư?")

    reply = Agent(FakeLlm([say("## Số dư\nVí **thứ nhất** còn __300.000 ₫__.")])).reply(messages, toolbox)

    assert reply.text == "Số dư\nVí thứ nhất còn 300.000 ₫."
    assert messages[-1] == {"role": "assistant", "content": reply.text}


def test_context_keeps_last_ten_turns_whole(toolbox):
    messages = [{"role": "system", "content": SYSTEM_PROMPT}]
    for i in range(11):
        messages.append({"role": "user", "content": f"turn {i}"})
        if i == 2:
            messages.append(
                {
                    "role": "assistant",
                    "content": None,
                    "tool_calls": [
                        {"id": "t", "type": "function", "function": {"name": "list_wallets", "arguments": "{}"}}
                    ],
                }
            )
            messages.append({"role": "tool", "tool_call_id": "t", "content": "{}"})
        messages.append({"role": "assistant", "content": f"answer {i}"})
    messages.append({"role": "user", "content": "turn 11"})
    llm = FakeLlm([say("ok")])

    Agent(llm).reply(messages, toolbox)

    sent = llm.requests[0]["messages"]
    assert sent[0]["role"] == "system"
    assert sent[1] == {"role": "user", "content": "turn 2"}
    assert sent[2]["tool_calls"][0]["id"] == "t"
    assert sum(m["role"] == "user" for m in sent) == 10
    assert messages[1] == {"role": "user", "content": "turn 0"}  # the stored conversation keeps everything


def test_plain_text_uses_plain_spaces():
    # Models write "400.000 ₫"; sent back to gpt-oss, such spaces make it repeat and garble its next reply.
    assert plain_text("400.000 ₫ và ví này") == "400.000 ₫ và ví này"


def test_reply_and_history_get_plain_spaces(toolbox):
    messages = [
        {"role": "system", "content": SYSTEM_PROMPT},
        {"role": "user", "content": "a"},
        {"role": "assistant", "content": "Tổng 400.000 ₫"},
        {"role": "user", "content": "b"},
    ]
    llm = FakeLlm([say("Còn 200.000 ₫")])

    reply = Agent(llm).reply(messages, toolbox)

    sent = llm.requests[0]["messages"]
    assert sent[2]["content"] == "Tổng 400.000 ₫"
    assert reply.text == "Còn 200.000 ₫"
    assert messages[-1]["content"] == "Còn 200.000 ₫"
