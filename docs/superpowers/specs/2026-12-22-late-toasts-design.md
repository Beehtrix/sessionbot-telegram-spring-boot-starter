# Late toasts — design (#172)

## Why

Every tap is answered after `sessionbot.telegram.callback-answer-timeout` (3 s) at the latest. A toast or alert that a
command or handler returns after that is dropped today, with a WARN. A command that waits on something slow can
therefore never tell the person how it went. In family-iot, switching an inverter's charge mode waits for a cloud
write, and its result toast never showed once.

## Goals

- Show a late toast or alert as a short message in the tap's chat, with a close button.
- A toast's message deletes itself after `sessionbot.telegram.late-answer-ttl` (1 minute). An alert's message stays
  until it is closed, as an alert waits for its OK.
- Log a shown late answer at DEBUG, not as a warning.
- Let an app keep today's behaviour with a property.

## Non-goals

- A tap on an inline message (inline mode) has no chat, so its late answer stays dropped.
- An answer with a `url` (a game) cannot be shown later, so it stays dropped.
- No change to the deadline itself, nor to an answer that comes in time.

## Anti-goals

- Never show a late answer to the whole group: a toast is seen by the tapper only.

## What Telegram does

Checked on the test bot on 2026-12-22:

- A send with the tap's `callback_query_id` in `ephemeral_message_parameters` is shown to the tapper only. It works
  even after `answerCallbackQuery` on that tap, but only up to about 15 s after the tap. Sends at +4 s to +14 s
  succeeded. At +15 s and +21 s Telegram refused: "query is too old and response timeout expired or query ID is
  invalid".
- A standalone ephemeral send (`receiver_user_id` only) needs the bot's admin rights (`BOT_NOT_ADMIN`).
- A tap on a button of an ephemeral message arrives with the message's `ephemeral_message_id` and `receiver_user`.
  `deleteEphemeralMessage` deletes it.

## Approaches for a group chat

- **(A) Privately to the tapper**, through the private sends a conversation already uses. **Chosen by the owner.**
  The audience is the same as a toast's. It works within ~15 s of the tap. After that, it works only if the bot is
  an admin.
- (B) Publicly in the group: always deliverable, but the whole group sees one member's toast.
- (C) Dropped in a group, as today.

## Decided

- **Where.** Today an answer is dropped at two places in `TelegramUpdateHandler`:
  - the command path, which also carries `Response` toasts and routed commands;
  - the handler path.

  At both, an `AnswerCallbackQuery` for the handled tap that loses its claim is shown late instead.
- **What.** A `SendMessage` in the tap's chat:
  - its text is the answer's text, as plain text (a toast has no markup);
  - its keyboard is one close row, with the `sessionbot:close` button and the `button.close` label.
- **To whom.**
  - In a private chat it is a plain message.
  - In any other chat it goes privately to the tapper, as a private conversation's sends go:
    1. a reply to the tap;
    2. if Telegram refuses that, a standalone ephemeral message;
    3. if Telegram refuses that too, nothing is sent, with a WARN.
- **How long.**
  - A toast's message is deleted after `late-answer-ttl` through `DeletionTimers`.
  - An alert's (`show_alert`) is not scheduled; its close button deletes it.
- **The switch.** `sessionbot.telegram.late-answer-ttl` is a `Duration`, `1m` by default. A zero or negative one
  keeps today's behaviour: the answer is dropped with today's WARN.
- **Not shown:**
  - an answer without text, at DEBUG, since nothing is lost;
  - an answer with a `url`, at WARN;
  - an answer to a tap without a chat, at WARN.
- **On by default**, as the issue asks. An existing bot upgrades without code changes, and a late answer it used to
  lose now shows.

## Left to the builder

- **My call, open to correction:** where the TTL lives. `CallbackAnswers` already owns the answer of a tap, so it carries the TTL
  next to the deadline, and the auto-configuration passes it.
- Names of the methods and the exact log texts.

## Risk

In a group where the bot is no admin, a late answer that comes more than ~15 s after the tap is still lost, with a
WARN. Only (B) would avoid that.
