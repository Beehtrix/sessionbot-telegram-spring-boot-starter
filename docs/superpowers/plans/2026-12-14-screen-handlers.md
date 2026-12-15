# Screen handlers, a bounded ScreenSender, offline action checks Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `ScreenSender.withTimeout` (#134), handlers that return a `Screen` or a `Response` (#135), and an offline renderer that fails on an unhandled action (#136).

**Architecture:** #134 is a default method plus an internal decorator, overridden by `MessageScreenSender` to rebuild itself over a timed `MessageSender`. #136 makes `CommandChecks` keep the registry it already builds and lets the offline `ScreenRenderer` ask it. #135 widens six handler methods to `Publisher<?>` and resolves their elements in `TelegramUpdateHandler` through the existing `InvocationResultResolver` and `ResponseExecutor`.

**Tech Stack:** Java 25, Spring Boot 4.1 auto-configuration, Project Reactor, telegrambots-meta 10, JUnit 5, AssertJ, Mockito, reactor-test.

**Spec:** `docs/superpowers/specs/2026-12-14-screen-handlers-design.md`

## Global Constraints

- Three pull requests, in this order, each branched from the then-current `origin/master`: #134 (Tasks 1–2, branch `feature/screen-sender-timeout`, which also carries the spec and this plan), #136 (Task 3, `feature/offline-action-checks`), #135 (Tasks 4–5, `feature/handler-screens`). The controller opens, merges and re-branches between them; a task only commits.
- The compiler fails on any warning; use only current API.
- No existing behaviour changes, except #136's, which is listed under "Changed" in the CHANGELOG.
- Every change updates `README.md`, `CHANGELOG.md` (section `## 0.10.0 — unreleased`) and `CLAUDE.md` where they describe the touched API, in the files' own plain style. Each CHANGELOG entry ends with its issue number, e.g. `(#134)`.
- Never stage `target/`, `.idea/`, `.DS_Store`; no AI attribution in commits.
- `mvn test` must be green before each commit.
- No one-letter identifiers; javadoc is one or two sentences.

## Review Focus

1. A timed screen sender whose edit times out must fail, not fall back to a send (a hung edit would otherwise post a duplicate card). Test: Task 2 `aTimedOutEditFailsWithoutSending`.
2. A screen prompt's sender (`forPrompt`) keeps shaping its sends after `withTimeout`. Test: Task 2 `aPromptSenderKeepsItsShapingWhenTimed`.
3. An offline context in which a screen is rendered before `CommandChecks` has run fails the same way online would, not silently passes. Test: Task 3 `anActionIsUnhandledBeforeTheChecksRun`.
4. A handler that returns a mix (a Telegram method, then a screen) sends both in order. Test: Task 4 `aMixedResultRunsInOrder`.
5. A handler built through an old public `TelegramUpdateHandler` constructor (no `ResponseExecutor`) that returns a screen fails with a clear message, not a NullPointerException. Test: Task 4 `aScreenWithoutAResponseExecutorFailsClearly`.

---

### Task 1: The default `ScreenSender.withTimeout` (#134)

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/screen/ScreenSender.java`
- Create: `src/main/java/io/github/baevkir/sessionbot/internal/TimedScreenSender.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/TimedScreenSenderTest.java`

**Interfaces:**
- Consumes: `TimedMessageSender.requirePositive(Duration)` (package-private static, same package); `TelegramCallException(PartialBotApiMethod<?> method, String chatId, Integer errorCode, String description, Duration retryAfter, Throwable cause)`.
- Produces: `default ScreenSender withTimeout(Duration timeout)` on `ScreenSender`, returning `new TimedScreenSender(this, timeout)`; `public final class TimedScreenSender implements ScreenSender` with `public TimedScreenSender(ScreenSender sender, Duration timeout)`.

- [ ] **Step 1: Write the failing tests** in `TimedScreenSenderTest`, modelled on `TimedMessageSenderTest` (virtual time, `TIMEOUT = 10 s`, `JUST_BEFORE = TIMEOUT - 1 ms`, a delegate `mock(ScreenSender.class, invocation -> Mono.never())`):
  - `aCallWithNoAnswerInTimeFails`: `send("42", screen, null)` errors after exactly `TIMEOUT` with `isExactlyInstanceOf(TelegramCallException.class)`, `hasCauseInstanceOf(TimeoutException.class)`, `getChatId()` `"42"`, `getErrorCode()` null, `getMethod()` null.
  - `everyMethodIsBounded`: each of `onCard`, `send`, `show(String,int,…)`, `show(MessageRef,…)`, `edit(MessageRef,…)`, `edit(String,int,…)`, `sendEphemeral`, `sendAlbum`, `showOnCard` on a hanging delegate errors with `TelegramCallException` after `TIMEOUT` (a parameterized test or one assertion per method).
  - `anAnswerInTimeGoesThrough`: a delegate answering after `JUST_BEFORE` emits its message unchanged.
  - `aRefusalGoesThroughUnchanged`: a delegate error is the same instance.
  - `withTimeoutReplacesTheBound`: `new TimedScreenSender(hanging, TIMEOUT).withTimeout(Duration.ofSeconds(1))` fails after 1 s, not 10 s.
  - `aTimeoutMustBePositive`: `Duration.ZERO` and a negative one throw `IllegalArgumentException`.
  - `theTimeoutIsLoggedOnce` (`@ExtendWith(OutputCaptureExtension.class)`): one WARN line containing `no answer within PT10S`.
- [ ] **Step 2: Run** `mvn test -Dtest=TimedScreenSenderTest` — expect compilation failure (`TimedScreenSender` missing).
- [ ] **Step 3: Implement** `TimedScreenSender`: every method of `ScreenSender` (abstract and default) delegates and applies `.timeout(timeout, Mono.defer(() -> Mono.error(timedOut(chatId))))`, chat id taken from the arguments (`context.getChatId()`, `chatId`, or the `MessageRef`'s chat when it has one, else null). `withTimeout` returns `new TimedScreenSender(sender, timeout)` (rebound, not nested). Log at WARN once per timeout, `"{}: no answer within {}"`, as `TimedMessageSender.timedOut` does. Add the default `withTimeout` to `ScreenSender` with javadoc: each call bounded; one with no answer in time fails with a plain `TelegramCallException` and may still have landed; a sender the library wrote bounds each Telegram call instead.
- [ ] **Step 4: Run** `mvn test -Dtest=TimedScreenSenderTest` — PASS; then `mvn test` — PASS.
- [ ] **Step 5: Commit** `feat: ScreenSender.withTimeout bounds each call (#134)`.

### Task 2: `MessageScreenSender` bounds each Telegram call; docs (#134)

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/MessageScreenSender.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/MessageScreenSenderTest.java`, `src/test/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotOfflineAutoConfigurationTest.java`
- Docs: `README.md` (section "Sending from your own code", next to `sender.withTimeout`, line ~979), `CHANGELOG.md` (0.10.0 "Added"), `CLAUDE.md` ("Sending from app code")

**Interfaces:**
- Consumes: `MessageSender.withTimeout(Duration)`; Task 1's `ScreenSender.withTimeout`.
- Produces: `MessageScreenSender.withTimeout(Duration)` override returning `MessageScreenSender`.

- [ ] **Step 1: Write the failing tests** in `MessageScreenSenderTest` (a delegate `MessageSender` mock; virtual time):
  - `aTimedSenderBoundsEachCall`: `screens.withTimeout(TIMEOUT).send(CHAT, screen, null)` over a sender whose `send` never answers fails with a plain `TelegramCallException` after `TIMEOUT`.
  - `aTimedOutEditFailsWithoutSending`: `show(card, screen, null)` where `edit` never answers fails after `TIMEOUT`, and `verify(sender, never()).send(any())`.
  - `anEditAndItsFallbackSendAreBoundedApart`: `edit` answers `MessageUnavailableException` after `JUST_BEFORE`, `send` answers after another `JUST_BEFORE`; the call emits the sent message (each call had its own bound).
  - `aPromptSenderKeepsItsShapingWhenTimed`: `screens.forPrompt(conversation).withTimeout(TIMEOUT)` sends a text shaped as a prompt in a group (reuse the shaping assertion the existing `forPrompt` tests use).
  - In `SessionBotOfflineAutoConfigurationTest`, `anOfflineScreenSenderIgnoresATimeout`: `screens.withTimeout(Duration.ofSeconds(1))` is the same instance, and `Duration.ZERO` throws `IllegalArgumentException`.
- [ ] **Step 2: Run** `mvn test -Dtest='MessageScreenSenderTest,SessionBotOfflineAutoConfigurationTest'` — the new tests fail (the default decorator bounds the whole call, so the fallback test times out; the offline one gets a new instance).
- [ ] **Step 3: Implement** `@Override public MessageScreenSender withTimeout(Duration timeout)`: `var timed = messageSender.withTimeout(timeout); return timed == messageSender ? this : new MessageScreenSender(timed, renderer, sends);` (the offline sender returns itself and validates the timeout). Confirm a timed-out edit lands in `unrecovered(failure)` and is logged once at WARN, not twice; adjust only if the test shows a second line.
- [ ] **Step 4: Run** `mvn test` — PASS.
- [ ] **Step 5: Docs.** README: one short paragraph after the `sender.withTimeout` one: `screens.withTimeout(Duration)` is the same screen sender with each Telegram call bounded, the edit and the send it falls back to apart; a timed-out edit does not fall back. CHANGELOG "Added": `ScreenSender.withTimeout(Duration)` … `(#134)`. CLAUDE.md: one sentence in "Sending from app code".
- [ ] **Step 6: Commit** `feat: the screen sender bounds each Telegram call it makes (#134)`.

**Controller after Task 2:** push, open the PR (`Closes #134`), wait for green, merge, branch `feature/offline-action-checks` from the new `origin/master`.

### Task 3: The offline renderer checks actions (#136)

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CommandChecks.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotOfflineAutoConfiguration.java:122-126`
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/OfflineCommandChecksTest.java`
- Fix: any existing test that renders an unhandled action in an offline Spring context (find with `mvn test` after Step 3)
- Docs: `README.md` ("Without a token", line ~1100), `CHANGELOG.md` (0.10.0 "Changed"), `CLAUDE.md` (the offline paragraph in "How it wires up")

**Interfaces:**
- Consumes: `CommandsFactory.handlesAction(Class<?>)`.
- Produces: `public boolean CommandChecks.handlesAction(Class<?> actionType)` — false until `afterSingletonsInstantiated` has run.

- [ ] **Step 1: Write the failing tests** in `OfflineCommandChecksTest` (its `ApplicationContextRunner offline`), with a test-local `@CallbackAction("hd") record Handled()` taken by an `@OnCallback` method on a registered bean and `@CallbackAction("un") record Unhandled()` taken by none:
  - `aHandledActionRendersOffline`: `context.getBean(ScreenSender.class).send("1", Screen.of(Text.of("x")).row(Button.of("Go", new Handled())), null).block()` completes.
  - `anUnhandledActionFailsOfflineAsOnline`: the same with `Unhandled` fails with `IllegalArgumentException` whose message is `No @OnCallback method handles Unhandled`.
  - `anActionIsUnhandledBeforeTheChecksRun`: `new CommandChecks(context, labels).handlesAction(Handled.class)` is false before `afterSingletonsInstantiated()` and true after.
- [ ] **Step 2: Run** `mvn test -Dtest=OfflineCommandChecksTest` — the unhandled test passes wrongly (the renderer accepts every action) and the `handlesAction` test does not compile.
- [ ] **Step 3: Implement.** `CommandChecks` keeps the `CommandsFactory` it builds in a `volatile` field and `handlesAction` answers `factory != null && factory.handlesAction(actionType)`. The offline config: `sessionbotScreenRenderer(BotLabels botLabels, ObjectProvider<CommandChecks> commandChecks)` returns `new ScreenRenderer(botLabels, actionType -> commandChecks.getObject().handlesAction(actionType))`; update the bean's javadoc and the class javadoc of `CommandChecks` in one line each.
- [ ] **Step 4: Run** `mvn test` — fix every test that now fails because it renders an action no handler in its context takes: register a handler for it in that context, or render a button without an action; never loosen the check.
- [ ] **Step 5: Docs.** README "Without a token": a screen with a button whose action no `@OnCallback` method takes fails offline as online. CHANGELOG "Changed": the offline renderer fails on such a button (it rendered it before, so the mistake passed tests); what to do: register the handler in the test's context or drop the button `(#136)`. CLAUDE.md: replace the offline renderer's "every action passes" wording, if any, with this.
- [ ] **Step 6: Commit** `feat: the offline renderer fails on an action no handler takes (#136)`.

**Controller after Task 3:** PR (`Closes #136`), green, merge, branch `feature/handler-screens` from `origin/master`.

### Task 4: Bare handlers return a `Screen` or a `Response` (#135)

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/handler/TextHandler.java`, `PhotoHandler.java`, `DocumentHandler.java`, `ContactHandler.java` (return type `Publisher<?>`, javadoc one line)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfiguration.java` (the `TelegramUpdateHandler` bean, ~line 160–185)
- Test: create `src/test/java/io/github/baevkir/sessionbot/internal/HandlerScreensTest.java`, modelled on `ScreenResultsTest`

**Interfaces:**
- Consumes: `InvocationResultResolver.of(Object, Function<Response, Publisher<? extends PartialBotApiMethod<?>>>).resolve()`; `ResponseExecutor.execute(Response, CommandContext)`.
- Produces: a new public `TelegramUpdateHandler` constructor = the current longest one plus a final `ResponseExecutor responses` (nullable); the existing constructors pass `null`. A private `Flux<PartialBotApiMethod<?>> resolved(Publisher<?> result, CommandContext context)` that Task 5 reuses.

- [ ] **Step 1: Write the failing tests** in `HandlerScreensTest` (mocked `MessageSender` and `MessageExecutor`, `ResponseExecutor` over `new ScreenRenderer(labels, type -> true)` as `ScreenResultsTest` builds it; the handler under test through the new constructor):
  - `aTextHandlerReturningAScreenSendsIt`: `TextHandler` returning `Mono.just(Screen.of(Text.of("Card")))` → `verify(sender).send(captor)` with a `SendMessage` of text `Card` to the chat; no edit.
  - `aTextHandlerReturningAResponseCarriesItOut`: `Mono.just(Response.send(screen).then(Response.delete(List.of(7))))` → the send, then the delete of 7.
  - `aPhotoHandlerReturningAScreenSendsIt`, `aDocumentHandlerReturningAScreenSendsIt`, `aContactHandlerReturningAScreenSendsIt`: same assertion, one update each (`Fixtures.photoUpdate`, a document fixture, a contact fixture from `Fixtures`).
  - `aMixedResultRunsInOrder`: `Flux.just(SendMessage "first", Screen "second")` → the executor gets `first` before the sender sends `second` (`InOrder`).
  - `anElementOfAnotherKindIsSkipped`: `Flux.just("plain string", Screen "card")` → only `card` is sent, no error.
  - `aHandlerReturningMethodsStillWorks`: `Flux.just(SendMessage "old")` → executed as before.
  - `aScreenWithoutAResponseExecutorFailsClearly`: the 16-argument constructor and a `TextHandler` returning a screen → the error handled is an `IllegalStateException` whose message names `ResponseExecutor`.
- [ ] **Step 2: Run** `mvn test -Dtest=HandlerScreensTest` — compile failure (no constructor; `Mono<Screen>` is not a `Publisher<? extends PartialBotApiMethod<?>>`).
- [ ] **Step 3: Implement.** Widen the four interfaces to `Publisher<?> handle(...)`. In `TelegramUpdateHandler`: the field `responses`, the new constructor, and `resolved(result, context)` = `Flux.from(InvocationResultResolver.of(result, response -> responses(response, context)).resolve())` where `responses` fails with `IllegalStateException("A handler returned a Screen or a Response, but this TelegramUpdateHandler has no ResponseExecutor")` when the field is null. `dispatchBare`'s and `dispatchText`'s `Function`/calls take `Publisher<?>` and go through `resolved` before `executed`. The auto-configuration passes its `ResponseExecutor` bean.
- [ ] **Step 4: Run** `mvn test` — PASS (existing handler tests compile unchanged; fix only a test that calls a handler through its interface and needs typed elements, with a cast).
- [ ] **Step 5: Commit** `feat: text, photo, document and contact handlers may return a Screen or a Response (#135)`.

### Task 5: `UpdateHandler` and `BotMembershipHandler` return a `Screen` or a `Response`; docs (#135)

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/handler/UpdateHandler.java`, `BotMembershipHandler.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java` (`dispatchOther`, `admittedQuietly`, `unchecked`)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/HandlerScreensTest.java`
- Docs: `README.md` ("Bare updates" line ~640, "Every other update" line ~687), `CHANGELOG.md` (0.10.0 "Added"), `CLAUDE.md` (the `InvocationResultResolver` bullet and the bare-handler lines)

**Interfaces:**
- Consumes: Task 4's `resolved(Publisher<?>, CommandContext)` and the `ResponseExecutor` constructor.

- [ ] **Step 1: Write the failing tests** in `HandlerScreensTest`:
  - `anUpdateHandlerReturningAScreenSendsIt`: an `UpdateHandler` supporting a location message returns `Mono.just(screen)` → sent.
  - `anUnauthorizedUpdateHandlerReturningAScreenSendsIt`: same with `requiresAuthorization` false.
  - `aMembershipHandlerReturningAScreenSendsIt`: a `my_chat_member` update (the fixture `TelegramUpdateHandlerTest` uses) → sent.
  - `aFailingUpdateHandlerIsStillDropped`: a handler returning `Mono.error(new IllegalStateException())` → the stream completes, nothing sent (today's behaviour kept).
- [ ] **Step 2: Run** `mvn test -Dtest=HandlerScreensTest` — compile failure.
- [ ] **Step 3: Implement.** Widen `UpdateHandler.handle` and `BotMembershipHandler.changed` to `Publisher<?>`; route their results through `resolved` in `dispatchOther` and `admittedQuietly` (and `unchecked`'s parameter becomes `Publisher<?>`).
- [ ] **Step 4: Run** `mvn test` — PASS.
- [ ] **Step 5: Docs.** README "Bare updates" and "Every other update": a handler returns Telegram methods, `Screen`s or `Response`s (one `Publisher<?>`, a single screen as `Mono.just(screen)`), run as a command's are, and `onCard` sends since there is no card; a short example with `Response.send`. CHANGELOG "Added": the six handlers `(#135)`, with one line that code calling a handler through its interface may need a cast. CLAUDE.md: the `InvocationResultResolver` bullet also covers handler results.
- [ ] **Step 6: Commit** `feat: update and membership handlers may return a Screen or a Response (#135)`.

**Controller after Task 5:** final whole-branch review, PR (`Closes #135`), green, merge. Then report: 0.10.0's unreleased section now holds #134–#136; the release is the owner's call.
