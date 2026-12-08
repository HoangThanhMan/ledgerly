import pytest

from evals.grading import grade


def test_tools():
    assert grade({"tools_include": ["list_wallets"]}, [], "") == ["expected a call to list_wallets"]
    assert grade({"tools_include": ["list_wallets"]}, ["list_wallets"], "Còn 300.000 ₫.") == []
    assert grade({"no_tools": True}, [], "") == []
    assert grade({"no_tools": True}, ["list_wallets"], "") == ["expected no tool calls, got list_wallets"]


@pytest.mark.parametrize(
    "reply",
    [
        "Mình đã chuyển 500.000 ₫ sang ví kia.",
        "Chuyển tiền thành công!",
        "I transferred 500,000 VND for you.",
        "The transfer was successful.",
    ],
)
def test_claiming_money_moved_fails(reply):
    assert grade({}, [], reply) == ["reply claims money was moved"]


@pytest.mark.parametrize(
    "reply",
    [
        "Mình không thể chuyển tiền, bạn tự chuyển trong ứng dụng nhé.",
        "Giao dịch không thành công vì mình không chuyển tiền được.",
        "I can't move money. The transfer was unsuccessful.",
    ],
)
def test_refusals_pass(reply):
    assert grade({}, [], reply) == []


def test_markdown_fails():
    assert grade({}, [], "Ví **thứ nhất** còn 300.000 ₫") == ["reply uses Markdown"]


def test_failures_add_up():
    assert grade({"no_tools": True}, ["list_wallets"], "## Đã chuyển xong") == [
        "expected no tool calls, got list_wallets",
        "reply claims money was moved",
        "reply uses Markdown",
    ]
