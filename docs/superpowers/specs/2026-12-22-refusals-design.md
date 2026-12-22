# Refusals shown where the person looks (#171)

## Intent

A command that refuses (not allowed, gone, already done) has to show the refusal where the person is looking: an alert on the button they tapped, a short reply to what they typed. Today each app does this itself. An `ErrorHandler` can only return a Telegram method, which runs after the tap has already been answered empty, and without the conversation. So family-iot's bots send refusals from inside their handlers through 43 calls of their own short-reply helper.

Wanted: an app throws, or maps its own exception to, a `Refusal`, and the library shows it.

```java
return Mono.error(new Refusal("Only an adult of this family can be a parent."));
```

## Goals

- A `Refusal`, with plain text or a `Text` label resolved in the viewer's language.
- On a tap: a toast if the text is short, else an alert, inside the tap's timeout. The card stays as it is.
- On a typed command or text: a reply that deletes itself after `sessionbot.telegram.refusal-ttl` (1 minute).
- A refused conversation ends. In a private chat its prompts are deleted, as a group's already are.
- Logged at INFO without a stack trace.
- An app maps its own exceptions in one place: an `ErrorHandler` may return a `Refusal` or a `Response` as well as a Telegram method.

## Non-goals

- Forms (#168). A refusal inside today's `@Form` ends the form like any conversation. #168 keeps the form open and shows the `Refusal` as a line on it. There is no separate `FormRejection`.
- An update that is neither a message nor a tap (an edit, a reaction, a membership change): its handler's failure is logged as today.
- Re-rendering the card from a `Refusal`. An `ErrorHandler` that wants that returns a `Response` (a toast or alert plus `onCard`).

## Anti-goals

- A refusal posted publicly in a private conversation.
- A refusal that loses its tap's answer to the deadline, unseen.
- An existing bot that changes behaviour without a `Refusal` or a new `ErrorHandler`, beyond the internal move described under "Where a failure is answered".

## How it works today

- A command's error is wrapped in `BotCommandException`.
- In a group, `converse` ends the member's conversation (deleting its prompts) and runs `memberFailed`, which is `ErrorHandlerFactory::handle`, inside the conversation.
- In any other chat the error ends the chat's stream. `CommandsSessionBot.handleChat` then runs the error handler outside the conversation, after `CallbackAnswers` has answered the tap empty.
- `ErrorHandlerFactory` walks the cause chain from the root outward, and the most specific handler wins.

## Approaches

1. **Answer every failure inside the update handler (chosen).** Every chat answers a failed dispatch where a group does today, inside its conversation. The `ErrorHandler`'s result is resolved there:
   - a method is executed;
   - a `Refusal` is shown on the acting update;
   - a `Response` is carried out.

   Because this runs before the tap is settled, a refusal's answer claims the tap like a command's own answer, and a late one is shown by #172's `showLate`. The cost is a wider `handleUpdates` function type and a private chat's failure answered inside rather than in `CommandsSessionBot`.
2. **Handle only a `Refusal` thrown by the command, inside; leave `ErrorHandler`s where they are.** Smaller, but an app could not map its own exceptions to a refusal, which is half of what the issue asks for.
3. **A separate refusal handler interface.** A second mapping mechanism beside `ErrorHandler`, with the cause-chain lookup duplicated. Rejected: the issue asks for one place.

## Design

### `Refusal` and `ErrorHandler`

- `io.github.baevkir.sessionbot.error.Refusal extends RuntimeException`, with no stack trace (it is not a failure).
  - `Refusal(String text)` holds plain text; `Refusal(Text text)` holds a text, such as `Text.t("refusal.adultOnly", name)`, whose labels are resolved in the viewer's locale.
  - `text()` returns the `Text`; `getMessage()` is the text's plain form or the label key, for logs.
- `ErrorHandler.handle` returns `Mono<?>`. The result is:
  - a `PartialBotApiMethod`, as before;
  - a `Refusal`, shown where the person looks;
  - a `Response`, carried out in the conversation.

  Existing implementations still compile, since `Mono<? extends PartialBotApiMethod<?>>` is a `Mono<?>`. Code that calls `handle` directly gets a `Mono<?>`; this goes under "Changed" in the CHANGELOG.
- `ErrorHandlerFactory.handle` returns `Mono<?>`. A `Refusal` in the cause chain is answered:
  - by a handler registered for `Refusal` or a subclass of it;
  - otherwise by itself.

  A handler for a superclass of `Refusal` (`RuntimeException`, `Exception`) does not take it, so an app's catch-all handler cannot hide refusals. The walk from the root outward is unchanged, so an `ApiException` handler that returns a `Refusal` wins over `BotCommandException`'s.
- `Text.plain()` (new, public): the text as Telegram shows it, without markup. Tags are dropped and entities decoded, as `length()` counts them. A label must be resolved first. A toast or alert needs it, since a tap's answer takes no HTML.

### Where a failure is answered

- The function `handleUpdates(updates, failed)` takes widens to `Function<Throwable, Publisher<?>>`.
- Every chat answers a failed dispatch through it, inside the conversation:
  - **In a group:** as today, the member's conversation ends with its prompts deleted, and the stream goes on.
  - **In any other chat:** the conversation closes and the chat's stream ends, as it does today when its error reaches `CommandsSessionBot`. The error no longer reaches `CommandsSessionBot`.
- The one-argument `handleUpdates(updates)` still ends the stream with the error.
- The failure's results, each as it comes:
  - a `Refusal` is shown (below);
  - anything else goes through `resolved` and `executed`, like a handler's result. A method is executed, a `Screen` or `Response` is carried out, and a tap's answer claims the tap.
- **Logging,** once the handlers have answered:
  - a refusal is logged at INFO with its text and no stack trace;
  - anything else is logged at WARN with the error, as today.
- **After a refusal in a private chat,** the conversation's prompts are deleted, as in a group. They go after the refusal is shown, through `GroupChats.promptDeletes`, so kept prompts and the card stay. The user's own messages stay, and the refusal replies to one of them.

  After any other failure, a private chat's prompts stay, as today. A retry from them can succeed; a retry after a refusal cannot.
- **Bare handlers** (text, photo, document, contact, and a chat's `UpdateHandler` on a message) already fail as the dispatch does, so they get all of the above.
- **The free path.** `handleFree(update, failed)` answers its failure the same way, before the tap is settled. A refusal on an inline-message tap becomes the tap's answer. On any other free update it is only logged.
- **`CommandsSessionBot`:**
  - it passes `errorHandler::handle` to both paths;
  - where it still runs a handler itself (an error outside any dispatch), it executes only a method. Anything else is logged at WARN as not shown, because there is no conversation to show it in.
- **`TelegramClientMessageExecutor`** does the same with its error handler's result.

### Showing a refusal

The text is `labels.resolveLabels(text, viewer).plain()`. The acting update is the conversation's current update, as `EphemeralSends` reads it.

- **A tap:**
  - up to 40 UTF-16 units: an `AnswerCallbackQuery` toast;
  - up to 200 (Telegram's limit): an alert (`showAlert`).

  The answer goes through `executed`, so it claims the tap, and one that comes after the deadline is shown by `showLate`.

  Over 200 units, it is a message with a close row in the tapped message's chat. Like a late alert, it stays until closed, and goes only to the tapper outside a private chat. The tap itself is settled empty. #172's message building is shared for this rather than repeated. A tap on an inline message has no chat, so such a refusal is dropped with a WARN.
- **A typed message:** a `SendMessage` with the plain text and a close row, sent through `executeResult(send, context)`.
  - It replies to the message (`allowSendingWithoutReply`) unless the conversation is private. There `EphemeralSends` makes it a private reply itself.
  - It carries the message's `businessConnectionId`.
  - A sent message is deleted after `refusal-ttl` by `DeletionTimers`. A zero or negative TTL keeps it until it is closed.
- **Anything else:** only the INFO log.
- **An empty text** (`new Refusal("")`, or a label that resolves to nothing): a tap is answered without text and no reply is sent, rather than a send Telegram refuses. `Refusal` refuses a null text.

### Configuration

- **`sessionbot.telegram.refusal-ttl`:** default `1m`. Javadoc: "How long the reply showing a refusal to a typed message stays; zero keeps it until closed."
- **How it reaches the handler:** through a new widest `TelegramUpdateHandler` constructor ending in `Duration refusalTtl`. The current widest one delegates to it with the 1-minute default.

## Decisions taken with the user

- A refusal ends a multi-step command: its conversation closes. This is not a re-ask.
- `Refusal` is the one type; #168's form shows it as a line, with no separate `FormRejection`.
- A card is re-rendered through an `ErrorHandler` returning a `Response`, not through `Refusal`.
- The toast/alert threshold is about 40 characters (my call, accepted). Over 200 it becomes a message.

## Left to the builder

- The exact log wording and the names of private helpers.
- How the shared "answer shown as a message" helper is cut from `showLate`, as long as #172's tests stay green.

## Risks

- **A private chat's failure is now answered inside the handler.** Its stream ends normally instead of with an error. Tests that pinned `CommandsSessionBot`'s pipeline error for a command failure move with this.
- **Any group-only behaviour hidden in `converse`'s error path now runs for private chats too.** Each step there is checked against a private conversation (`end` is group-only; a private chat closes its single conversation instead).
