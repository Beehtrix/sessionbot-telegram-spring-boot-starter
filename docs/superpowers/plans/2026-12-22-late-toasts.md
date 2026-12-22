# Late Toasts Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A toast or alert that a command or handler returns after its tap's deadline is shown as a short message
(`sessionbot.telegram.late-answer-ttl`) instead of being dropped (#172).

**Architecture:** `CallbackAnswers` carries the late-answer TTL next to the deadline. Today `TelegramUpdateHandler`
drops an `AnswerCallbackQuery` that loses its claim at two places. Both now hand that answer and the tap from the
`CallbackAnswers.Pending` in the Reactor context to one `showLate` method. That method sends the answer's text with a
close row:

- in a private chat, plainly;
- elsewhere, privately to the tapper through the existing `sentPrivately`.

It schedules a toast's deletion on `DeletionTimers`.

**Tech Stack:** Java 25, Spring Boot 4, Reactor, telegrambots 10, JUnit 5, Mockito, AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-22-late-toasts-design.md`

## Global Constraints

- The property is `sessionbot.telegram.late-answer-ttl`, a `Duration`, `1m` by default. A zero or negative one keeps
  today's behaviour: the answer is dropped with today's WARN.
- A toast's message is deleted after the TTL. An alert's (`show_alert`) is never scheduled for deletion.
- The message's text is the answer's text, with no parse mode. Its keyboard is one row with one button: text
  `labels().closeButton()`, callback data `DeletionTimers.CLOSE_DATA`.
- Not shown:
  - an answer without text (`StringUtils.hasText` false) is logged at DEBUG;
  - an answer with a `url`, or a tap whose callback query has no `message` (an inline message), is logged at WARN.
- A shown late answer is logged at DEBUG.
- Only a `private` chat (`Chat.isUserChat()`) sends plainly. Any other chat goes through `sentPrivately`, built on
  `CommandContext.of(tap)`.
- The compiler fails on any warning.
- Members are ordered public-first, with no one-letter identifiers and short javadoc.
- Never add AI attribution to commits.

## Review Focus

1. **A late answer for another tap than the one being handled** (a command answering an earlier tap of its
   conversation) has its claim granted (`claim` returns true for another query id), so it is never shown late. Pinned
   by the existing "a command that answers a later tap of its conversation answers that tap, once" test staying green.
2. **An answer in time** still goes out as an `AnswerCallbackQuery`, with no message. Pinned in Task 1
   (`anAnswerInTimeIsNotShownAsAMessage`).
3. **A late answer that Telegram refuses** in every form never ends the chat's stream with an error. Pinned in Task 2
   (`aLateToastTelegramRefusesIsDroppedQuietly`).
4. **A late answer on the free path** (a tap on an inline message) has no chat. It is dropped and never throws.
   Pinned in Task 1 (`aLateAnswerToAnInlineTapIsDropped`).
5. **The `Response` toast** goes through the same command path. Pinned in Task 1 by the updated `ScreenResultsTest`.

---

### Task 1: Late answers shown in a private chat, with the switch

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CallbackAnswers.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java` (the two drop sites in
  `dispatchCommand`'s `doOnEach` and in `executed`, a new private `showLate`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotProperties.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfiguration.java:183`
- Create: `src/test/java/io/github/baevkir/sessionbot/internal/LateAnswersTest.java`
- Modify: `src/test/java/io/github/baevkir/sessionbot/internal/ScreenResultsTest.java`
  (`aToastAfterTheDeadlineIsNotSent`)
- Modify: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfigurationTest.java`

**Interfaces:**
- Produces:
  - `CallbackAnswers(MessageExecutor, Duration timeout, Duration lateAnswerTtl, Scheduler)`. The existing
    three-argument constructor stays and passes `Duration.ofMinutes(1)`.
  - `Duration CallbackAnswers.lateAnswerTtl()`.
  - `SessionBotProperties.getLateAnswerTtl()`.
  - `private void showLate(AnswerCallbackQuery answer, UpdateWrapper tap)` in `TelegramUpdateHandler`.

- [ ] **Step 1: Write the failing tests**

`LateAnswersTest` follows `TelegramUpdateHandlerEphemeralTest`'s setup:

- a mocked `TelegramClient` behind a `TelegramClientMessageExecutor`. It answers a `SendMessage` with a message (an
  ephemeral one when it carries ephemeral parameters) and records each send.
- a `DeletionTimers` spy.
- a handler built with `new CallbackAnswers(executor, Duration.ZERO, ttl, Schedulers.parallel())`, so the deadline
  answers every tap at once.

Its `@BotCommand("late", hidden = true)` bean (the class carries `@SuppressWarnings("removal")`) has
`@CommandMethod(arguments = …)` methods. Each returns `Mono.delay(Duration.ofMillis(300)).thenReturn(answer)` for
the tap (`context.getCurrentUpdate().orElse(context.getCommandUpdate())`):

| arguments | answer |
|-----------|--------|
| `toast` | text `Saved` |
| `alert` | text `Careful`, `showAlert(true)` |
| `empty` | no text |
| `url` | text `Play`, url `https://example.org/game` |

Tests:

- `aLateToastIsShownAsAMessageThatDeletesItself`: tap `/late?toast` (`Fixtures.buttonCommandWrapper`) with the TTL
  `1m`. Expected:
  - exactly one `SendMessage`, with chat `Fixtures.CHAT_ID`, text `Saved` and a `null` parse mode;
  - its keyboard is one row whose one button has data `sessionbot:close`;
  - `verify(timers).schedule(MessageRef.of(sent), Duration.ofMinutes(1))`.
- `aLateAlertStaysUntilClosed`: `/late?alert` sends `Careful`, and `verify(timers, never()).schedule(any(), any())`.
- `aLateAnswerWithoutTextShowsNothing`: `/late?empty` sends no `SendMessage`.
- `aLateUrlAnswerIsDropped`: `/late?url` sends no `SendMessage`.
- `aZeroTtlKeepsTheLateAnswerDropped`: with the TTL `Duration.ZERO`, `/late?toast` sends no `SendMessage`.
- `anAnswerInTimeIsNotShownAsAMessage`: a guard that already passes. With the deadline `30s`, `/late?toast` executes
  an `AnswerCallbackQuery` with text `Saved` and no `SendMessage`.
- `aLateAnswerToAnInlineTapIsDropped`: a guard that already passes. An `UpdateHandler` on
  `Fixtures.inlineTapUpdate(1, "inline-1", "x")` returns the late answer through `handleFree`, which completes with no
  `SendMessage` and no error.

`ScreenResultsTest`: rename `aToastAfterTheDeadlineIsNotSent` to `aToastAfterTheDeadlineIsShownAsAMessage`. Keep its
assertion on the answers, and add that the executor got a `SendMessage` with text `Late`.

`SessionBotAutoConfigurationTest.lateAnswerTtlBinds`, modelled on `callbackAnswerTimeoutBinds`: `1m` by default,
`30s` from `sessionbot.telegram.late-answer-ttl=30s`.

- [ ] **Step 2: Run them and watch them fail**

Run: `mvn -q test -Dtest='LateAnswersTest,ScreenResultsTest,SessionBotAutoConfigurationTest' > target/step.log 2>&1`

Expected: a compile failure on the four-argument `CallbackAnswers` and `getLateAnswerTtl`. Once those exist as
stubs, `aLateToastIsShownAsAMessageThatDeletesItself`, `aLateAlertStaysUntilClosed` and
`aToastAfterTheDeadlineIsShownAsAMessage` fail, finding no `SendMessage`. The two guards pass.

- [ ] **Step 3: Implement**

- `SessionBotProperties.lateAnswerTtl = Duration.ofMinutes(1)`, with javadoc: "How long the message showing a toast
  that came after `callback-answer-timeout` stays; an alert's stays until closed. Zero drops such an answer, as before
  0.11.0."
- The auto-configuration passes it to `CallbackAnswers`.
- `CallbackAnswers` keeps the TTL and gets the getter.
- In `TelegramUpdateHandler`, both drop sites call one helper. It reads the `Pending` from the context view and calls
  `showLate(answer, pending.update())`.
- `showLate` follows the Global Constraints, in order:
  1. a non-positive TTL gives today's WARN;
  2. no text gives DEBUG;
  3. a url, or a callback query without a message, gives WARN;
  4. otherwise the `SendMessage` goes out through `executeResult(send)`;
  5. a returned `Message` is scheduled on `deletionTimers` unless the answer is an alert, and a DEBUG line is logged.

  In this task every chat sends plainly. Task 2 routes the other chats.

- [ ] **Step 4: Run the tests**

Run: `mvn -q test -Dtest='LateAnswersTest,ScreenResultsTest,SessionBotAutoConfigurationTest' > target/step.log 2>&1`

Expected: all pass.

- [ ] **Step 5: Run the whole suite**

Run: `mvn test > target/suite.log 2>&1`

Expected: `BUILD SUCCESS`, and no line matching `^\[WARNING\] .*\.java:\[`.

- [ ] **Step 6: Commit**

```bash
git add src/test/java/io/github/baevkir/sessionbot/internal/LateAnswersTest.java <the modified files>
git commit -m "feat: show a toast that comes after its tap's deadline as a message (#172)"
```

### Task 2: Privately to the tapper outside a private chat

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java` (`showLate`)
- Modify: `src/test/java/io/github/baevkir/sessionbot/internal/LateAnswersTest.java`

**Interfaces:**
- Consumes: `showLate` from Task 1, and the existing `sentPrivately(PartialBotApiMethod<?>, CommandContext)`.

- [ ] **Step 1: Write the failing tests**

They tap in a group with `Fixtures.wrap(Fixtures.groupTapUpdate(1, 300, Fixtures.alice(), "/late?toast"))`. The
mock's refusal predicate throws `TelegramApiRequestException` "Bad Request: BOT_NOT_ADMIN" for the sends it names.

- `aLateToastInAGroupGoesOnlyToTheTapper`:
  - the one `SendMessage` has ephemeral parameters with receiver `alice().getId()` and callback query `cb-1`;
  - no send without ephemeral parameters;
  - `schedule` gets an `MessageRef.Ephemeral`.
- `aRefusedPrivateReplyIsSentStandalone`: the predicate refuses a send that names a callback query. A second send
  goes out with receiver `alice().getId()` and no callback query.
- `aLateToastTelegramRefusesIsDroppedQuietly`: the predicate refuses every ephemeral send. The stream completes
  without error, and nothing is sent publicly.

- [ ] **Step 2: Run them and watch them fail**

Run: `mvn -q test -Dtest=LateAnswersTest > target/step.log 2>&1`

Expected: the three group tests fail, since Task 1 sends the late answer publicly.

- [ ] **Step 3: Implement**

In `showLate`, a tap whose chat is not `isUserChat()` sends through
`sentPrivately(send, CommandContext.of(tap.getUpdate()))`. A private chat keeps `executeResult(send)`.

- [ ] **Step 4: Run the tests, then the whole suite**

Run: `mvn -q test -Dtest=LateAnswersTest > target/step.log 2>&1`, then `mvn test > target/suite.log 2>&1`

Expected: all pass, `BUILD SUCCESS`, and no compiler warnings.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java src/test/java/io/github/baevkir/sessionbot/internal/LateAnswersTest.java
git commit -m "feat: a late toast outside a private chat goes only to the tapper (#172)"
```

### Task 3: Documentation

**Files:**
- Modify: `README.md`: the tap-answer paragraph in "Parameters" (it starts "Every button tap is answered"), and the
  configuration reference table after `callback-answer-timeout`.
- Modify: `CHANGELOG.md`: 0.11.0 "Changed".
- Modify: `CLAUDE.md`: the `CallbackAnswers` bullet in "Core processing flow".

- [ ] **Step 1: README**

The paragraph says that an answer which comes after the timeout is shown as a message, not dropped:

- in a private chat, as a plain message;
- in any other chat, to the tapper only, which Telegram allows within about 15 s of the tap, or later only when the
  bot is an admin;
- it holds the toast's text and a close button;
- a toast's message is deleted after `late-answer-ttl` (1 minute), and an alert's stays until it is closed;
- a `url` answer and an answer to a tap on an inline message are still dropped;
- `late-answer-ttl: 0` keeps today's behaviour.

The table gets the row: `sessionbot.telegram.late-answer-ttl` | `1m` | the property's javadoc.

- [ ] **Step 2: CHANGELOG, under 0.11.0 "Changed"**

> - A toast or alert that comes after `callback-answer-timeout` is shown as a message with a close button instead of
>   being dropped (#172): plainly in a private chat, elsewhere to the tapper only (within ~15 s of the tap, or later if
>   the bot is an admin). A toast's message deletes itself after `sessionbot.telegram.late-answer-ttl` (1 minute); an
>   alert's stays until closed. `late-answer-ttl: 0` keeps the old behaviour.

- [ ] **Step 3: CLAUDE.md**

After the sentence about `dispatchCommand` claiming the tap, add:

> An answer that loses its claim, because the deadline answered the tap first, is shown late by `showLate`. It
> becomes a message with a close row: plain in a private chat, through `sentPrivately` elsewhere. A toast's is
> deleted after `CallbackAnswers.lateAnswerTtl` (`late-answer-ttl`); an alert's stays. One without text, with a url,
> or for a tap without a chat is dropped, and a non-positive TTL drops every one.

- [ ] **Step 4: Run the whole suite**

Run: `mvn test > target/suite.log 2>&1`

Expected: `BUILD SUCCESS`.

- [ ] **Step 5: Commit**

```bash
git add README.md CHANGELOG.md CLAUDE.md
git commit -m "docs: late toasts shown as messages (#172)"
```
