"""The assistant's HTTP API: chat with the assistant about your wallets, and keep the conversations."""

import logging
from collections.abc import Callable
from datetime import date
from typing import Annotated, Literal

import httpx
import uvicorn
from fastapi import FastAPI, Header
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, Response
from pydantic import BaseModel, Field, StringConstraints

from assistant.agent import Agent, user_message
from assistant.auth import subject_of
from assistant.conversations import ConversationStore
from assistant.database import Database
from assistant.ledger_client import LedgerClient, LedgerError, LedgerUnavailable
from assistant.llm import LlmClient, LlmUnavailable, OpenAICompatClient
from assistant.settings import Settings
from assistant.titles import TitleWriter
from assistant.tools import ToolBox

log = logging.getLogger(__name__)


class RenameRequest(BaseModel):
    title: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=60)]


class ChatRequest(BaseModel):
    conversationId: str | None = None
    message: Annotated[str, Field(min_length=1, max_length=2000)]
    language: Literal["vi", "en"] = "vi"


class _Problem(Exception):
    def __init__(self, status: int, slug: str, title: str):
        self.status, self.slug, self.title = status, slug, title


def _problem(status: int, slug: str, title: str) -> JSONResponse:
    return JSONResponse(
        {"type": f"/problems/{slug}", "title": title, "status": status},
        status_code=status,
        media_type="application/problem+json",
    )


def _caller(authorization: str | None) -> tuple[str, str]:
    scheme, _, token = (authorization or "").partition(" ")
    if scheme.lower() != "bearer" or not token:
        raise _Problem(401, "unauthenticated", "Sign in first")
    try:
        return token, subject_of(token)
    except ValueError as error:
        raise _Problem(401, "unauthenticated", "Sign in first") from error


def create_app(
    settings: Settings,
    llm: LlmClient,
    http: httpx.Client,
    conversations: ConversationStore | None = None,
    today: Callable[[], str] = lambda: date.today().isoformat(),
    titles: Callable[[str, str, str], str | None] | None = None,
) -> FastAPI:
    # Names a new conversation from its first question and answer; None leaves the shortened question.
    titles = titles or TitleWriter(llm)
    conversations = conversations or ConversationStore(Database(settings.database_path))
    agent = Agent(llm)
    app = FastAPI(title="Ledgerly assistant")
    app.add_middleware(
        CORSMiddleware,
        allow_origins=[settings.allowed_origin],
        allow_methods=["GET", "POST", "PATCH", "DELETE"],
        allow_headers=["Authorization", "Content-Type"],
    )

    @app.exception_handler(_Problem)
    def problem_handler(request, problem: _Problem):
        return _problem(problem.status, problem.slug, problem.title)

    def verified(authorization: str | None) -> tuple[LedgerClient, str]:
        """The caller, once ledger-app has accepted their token. The token is only decoded here, so this runs before
        anything is read from the database or costs any LLM quota."""
        token, sub = _caller(authorization)
        ledger = LedgerClient(settings.ledgerly_api_url, token, http)
        try:
            ledger.list_wallets()
        except (LedgerError, LedgerUnavailable) as error:
            raise _translate(error) from error
        return ledger, sub

    @app.post("/assistant/chat")
    def chat(request: ChatRequest, authorization: Annotated[str | None, Header()] = None):
        ledger, sub = verified(authorization)
        conversation = conversations.get_or_create(request.conversationId, sub)
        if not conversations.begin(conversation.id):
            raise _Problem(409, "conversation-busy", "A reply in this conversation is still being written")
        try:
            conversation.messages.append(user_message(request.message, today(), request.language))
            try:
                reply = agent.reply(conversation.messages, ToolBox(ledger), request.language)
            except Exception as error:
                # Nothing is saved: a turn that failed half way is dropped, so the conversation stays valid.
                raise _translate(error) from error
            if not conversation.transcript and not conversation.renamed:
                conversation.title = titles(request.message, reply.text, request.language) or ""
            conversation.transcript.append({"role": "user", "text": request.message})
            conversation.transcript.append({"role": "assistant", "text": reply.text})
            conversations.save(conversation)
        finally:
            conversations.end(conversation.id)
        return {
            "conversationId": conversation.id,
            "title": conversation.title,
            "reply": reply.text,
        }

    @app.get("/assistant/conversations")
    def list_conversations(authorization: Annotated[str | None, Header()] = None):
        _, sub = verified(authorization)
        return {
            "items": [
                {"id": c.id, "title": c.title, "updatedAt": c.updated_at.isoformat()} for c in conversations.recent(sub)
            ]
        }

    @app.get("/assistant/conversations/{conversation_id}")
    def get_conversation(conversation_id: str, authorization: Annotated[str | None, Header()] = None):
        _, sub = verified(authorization)
        conversation = conversations.find(conversation_id, sub)
        if conversation is None:
            raise _Problem(404, "conversation-not-found", "No such conversation")
        return {
            "id": conversation.id,
            "title": conversation.title,
            # Conversations saved by older versions also list proposal ids: those are left out.
            "messages": [{"role": entry["role"], "text": entry["text"]} for entry in conversation.transcript],
        }

    @app.patch("/assistant/conversations/{conversation_id}")
    def rename_conversation(
        conversation_id: str, request: RenameRequest, authorization: Annotated[str | None, Header()] = None
    ):
        _, sub = verified(authorization)
        if not conversations.rename(conversation_id, sub, request.title):
            raise _Problem(404, "conversation-not-found", "No such conversation")
        return {"id": conversation_id, "title": request.title}

    @app.delete("/assistant/conversations/{conversation_id}", status_code=204)
    def delete_conversation(conversation_id: str, authorization: Annotated[str | None, Header()] = None):
        _, sub = verified(authorization)
        # A turn still running would save the conversation again when it ends.
        if not conversations.begin(conversation_id):
            raise _Problem(409, "conversation-busy", "A reply in this conversation is still being written")
        try:
            if not conversations.delete(conversation_id, sub):
                raise _Problem(404, "conversation-not-found", "No such conversation")
        finally:
            conversations.end(conversation_id)
        return Response(status_code=204)

    @app.get("/health")
    def health():
        return {"status": "UP"}

    return app


def _translate(error: Exception) -> Exception:
    if isinstance(error, LedgerError) and error.status == 401:
        return _Problem(401, "unauthenticated", "The session has expired")
    if isinstance(error, LedgerUnavailable | LedgerError):
        return _Problem(502, "ledgerly-unavailable", "Ledgerly could not be reached")
    if isinstance(error, LlmUnavailable):
        return _llm_problem(error)
    return error


def _llm_problem(error: LlmUnavailable) -> _Problem:
    if error.status == 413:
        return _Problem(503, "conversation-too-long", "The conversation is too long for the model")
    if error.status == 400:
        return _Problem(503, "assistant-failed", "The model could not handle this message")
    if error.status in (401, 403, 404):
        log.error("the LLM provider refused the configuration: %s", error)
        return _Problem(503, "assistant-misconfigured", "The assistant is misconfigured")
    return _Problem(503, "assistant-unavailable", "The assistant is busy")


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    settings = Settings.from_env()
    llm = OpenAICompatClient(
        settings.llm_base_url, settings.llm_api_key, settings.llm_model, timeout=settings.llm_timeout_seconds
    )
    app = create_app(settings, llm, httpx.Client(timeout=10))
    uvicorn.run(app, host="0.0.0.0", port=8090)
