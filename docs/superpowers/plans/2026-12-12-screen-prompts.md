# Parameter renderers that return a Screen: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `ScreenParameterRenderer` returns a `Response` whose messages are full prompts, and a prompt shown on a card
keeps that card, which a prompt may also move to a message it sends.

**Architecture:** `ConversationState` learns two things: kept prompts (matched, never deleted) and the conversation's
card (the opening card, or the message a prompt moved it to). `ResponseExecutor` gains a prompt mode that runs a
response through a `MessageScreenSender` whose sends are shaped as prompts and records what every step showed.
`CommandsDispatcher.prompt` calls a screen renderer and runs its response in that mode.

**Tech Stack:** Java 25, Spring Boot 4.1, Project Reactor, telegrambots 10, JUnit 5, AssertJ, Mockito.

**Spec:** `docs/superpowers/specs/2026-12-12-screen-prompts-design.md`

## Global Constraints

- Nothing changes for a bot that has no `ScreenParameterRenderer`: every existing test stays green unchanged.
  Only a screen prompt adds to the kept messages or moves the card.
- The build fails on any warning, so use no deprecated telegrambots API.
- Identifiers have no single letter (a classic `for` index excepted). Members go public-first, records last. Javadoc
  is a sentence or two.
- Commits use conventional messages with no AI attribution trailer. `git add` every new file, and never stage
  `target/`.
- Test commands: `mvn test -Dtest=<Class>` while working, then `mvn test` (the whole suite) at the end of a task.

## Review Focus

1. A prompt that edits a message the conversation itself sent (paging its own calendar) must leave that message
   deletable at the end. Pinned by Task 1 `anEditedSentPromptIsNotKept` and Task 2
   `aPromptEditingASentPromptLeavesItDeletable`.
2. Some bots use no screen renderer, but a later update of the conversation taps the opening card. That card is still
   deleted at the end, as before. Pinned by Task 1 `anUntouchedOpeningCardTappedLaterIsDeletedAsBefore`.
3. When another member taps a card prompt in a group, they get `conversation.notYours` and the command does not run.
   Pinned by Task 3 `anotherMembersTapOnACardPromptIsNotTheirs`.
4. A screen prompt that fails to render (empty text, say) is the command's error, not an unhandled exception. Pinned by
   Task 3 `aScreenPromptThatFailsToRenderIsTheCommandsError`.
5. A command's own response, not a prompt, sends nothing shaped as a prompt and records nothing. Pinned by Task 2
   `aCommandsOwnSendIsNotShaped`.

---

### Task 1: Kept prompts and the conversation's card in `ConversationState`

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/ConversationState.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/GroupChats.java` (`prompts(conversation)`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/DispatcherBotCommand.java` (`conversationMessages`)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/ConversationStateTest.java` (new `@Nested class Cards`)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/GroupChatsTest.java`
- Create (test): `src/test/java/io/github/baevkir/sessionbot/internal/KeptMessagesTest.java`

**Interfaces:**
- Produces, in `ConversationState`:
  - `public ConversationState addKeptPrompt(MessageRef ref)` records a message the current step showed by editing it
    as a prompt for the parameter being asked (`asking`). It is kept at the end unless the conversation itself sent
    it as a prompt, in which case it is only re-recorded, exactly as `addQuestionMessage` re-records an edited prompt.
  - `public ConversationState moveCard(Message message)` makes a message a prompt sent in place of the card into the
    conversation's card. It is also a kept prompt of the parameter being asked.
  - `public Optional<MessageRef> getCardRef()` returns the moved card, else `getOpeningCallbackMessageRef()`.
  - `public Optional<MaybeInaccessibleMessage> getCardMessage()` returns the moved card's `Message`, else
    `getOpeningCallbackMessage()`.
  - `public boolean isKept(MessageRef ref)`.
  - `static Optional<MessageRef> cardRefOf(CommandContext context)` and
    `static Optional<MaybeInaccessibleMessage> cardMessageOf(CommandContext context)` are package-private. For a
    `ConversationState` they return its card; for any other context, its opening card.

- [ ] **Step 1: Write the failing tests**

In `ConversationStateTest` (`CHAT_ID` is `Fixtures.CHAT_ID`; a button command's card is message 100):

```java
@Nested
class Cards {

    @Test
    void aKeptPromptIsAskedAndIsTheLatest() {
        var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/task"));
        conversation.asking(new AskedParameter("due", 0)).addKeptPrompt(MessageRef.chat(CHAT_ID, 100));

        assertThat(conversation.asked(MessageRef.chat(CHAT_ID, 100))).isTrue();
        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 100))).isTrue();
        assertThat(conversation.latestPrompt()).map(Prompt::asked).contains(new AskedParameter("due", 0));
        assertThat(conversation.getQuestionMessages()).isEmpty();
    }

    @Test
    void anEditedSentPromptIsNotKept() {
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
        conversation.asking(new AskedParameter("due", 0)).addQuestionMessage(Fixtures.message(CHAT_ID, 200, "Due?"));
        conversation.addKeptPrompt(MessageRef.chat(CHAT_ID, 200));

        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 200))).isFalse();
        assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(200);
    }

    @Test
    void theOpeningCardIsTheCardUntilAPromptMovesIt() {
        var conversation = ConversationState.forCommand(Fixtures.buttonCommandWrapper("/task"));
        assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT_ID, 100));

        conversation.asking(new AskedParameter("due", 0)).moveCard(Fixtures.message(CHAT_ID, 500, "Due?"));

        assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT_ID, 500));
        assertThat(conversation.getCardMessage()).map(MaybeInaccessibleMessage::getMessageId).contains(500);
        assertThat(conversation.getOpeningCallbackMessageRef()).contains(MessageRef.chat(CHAT_ID, 100));
        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 500))).isTrue();
        assertThat(conversation.asked(MessageRef.chat(CHAT_ID, 500))).isTrue();
    }

    @Test
    void aTypedCommandHasNoCardUntilAPromptMovesOne() {
        assertThat(ConversationState.forCommand(Fixtures.commandWrapper("/task")).getCardRef()).isEmpty();
    }

    @Test
    void aRefreshKeepsTheCardAndTheKeptPrompts() {
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task"));
        conversation.asking(new AskedParameter("due", 0)).moveCard(Fixtures.message(CHAT_ID, 500, "Due?"));
        conversation.addKeptPrompt(MessageRef.chat(CHAT_ID, 300));

        var refreshed = conversation.refresh(Fixtures.answerWrapper(2, 500, "#refreshContext"));

        assertThat(refreshed.getCardRef()).contains(MessageRef.chat(CHAT_ID, 500));
        assertThat(refreshed.isKept(MessageRef.chat(CHAT_ID, 300))).isTrue();
    }

    @Test
    void aTapOnAKeptPromptAnswersItsPosition() {
        var conversation = ConversationState.forCommand(Fixtures.commandWrapper("/task?a"));
        conversation.asking(new AskedParameter("due", 1)).addKeptPrompt(MessageRef.chat(CHAT_ID, 100));
        conversation.addUpdate(Fixtures.answerWrapper(2, 100, "x"));

        assertThat(conversation.getAnswers()).containsExactly("a", "x");
    }
}
```

In `GroupChatsTest`, add `promptDeletesLeaveKeptPrompts`. Set up a group conversation with a sent prompt 200
(`addQuestionMessage`) and a kept prompt 100 (`addKeptPrompt`). `GroupChats.promptDeletes(conversation)` must hold
exactly one `DeleteMessage`, with message id 200.

Create `KeptMessagesTest`, set up as `AnswerPositionsTest` (`AnnotationConfigApplicationContext` over
`FixtureCommandConfig`, `new DispatcherBotCommand(bean, context)`). Its fixture is
`@BotCommand("keep") KeepCommand` with `@CommandMethod(arguments = "{due}")`, returning a `SendMessage` of `due` to
the injected `String chatId`. Each test opens the conversation with `ConversationState.forCommand(...)`, records the
prompt with `.asking(new AskedParameter("due", 0)).startProgress()`, adds the answering update, runs
`Flux.from(command.process(conversation)).collectList().block()`, and then looks at the `DeleteMessage`s:
- `aKeptPromptIsNotDeletedWhenTheCommandEnds`: card 100 (`buttonCommandWrapper("/keep")`), `addKeptPrompt(chat 100)`,
  update `answerWrapper(2, 100, "today")`. Expect no `DeleteMessage` for 100.
- `aSentPromptIsStillDeletedWhenTheCommandEnds`: `commandWrapper("/keep")`, `addQuestionMessage(message 200)`, update
  `answerWrapper(2, 200, "today")`. Expect a `DeleteMessage` for 200.
- `anUntouchedOpeningCardTappedLaterIsDeletedAsBefore`: `buttonCommandWrapper("/keep")`, `addQuestionMessage(message
  200)`, update `answerWrapper(2, 100, "today")` (an answer button on the card). Expect `DeleteMessage`s for 100 and
  200.

- [ ] **Step 2: Run them and watch them fail**

Run: `mvn test -Dtest='ConversationStateTest,GroupChatsTest,KeptMessagesTest'`
Expected: compilation fails, since `addKeptPrompt`, `moveCard`, `getCardRef`, `getCardMessage` and `isKept` are
undefined.

- [ ] **Step 3: Implement**

In `ConversationState`:
- Add `kept`, a `LinkedHashSet<MessageRef>`, and the moved card as a `Message` field (`null` until a prompt moves it).
- `addQuestionMessage`, `addKeptPrompt` and `moveCard` all update `prompts` through one private helper, which holds
  today's rule from `addQuestionMessage`: a new ref is appended, and a known ref asking another parameter moves to the
  end.
- `asked(ref)` checks `prompts` instead of `questionMessages`, so kept prompts route in a group. The result is the
  same for sent prompts.
- `refresh` copies `kept` and the moved card.
- Update the javadoc of `prompts` and `latestPrompt` to say "recorded" rather than "sent".

`GroupChats.prompts(conversation)` and `DispatcherBotCommand.conversationMessages` both leave out every ref for which
`conversation.isKept(ref)` is true.

- [ ] **Step 4: Run them and watch them pass**

Run: `mvn test -Dtest='ConversationStateTest,GroupChatsTest,KeptMessagesTest'`
Expected: PASS.

- [ ] **Step 5: Whole suite, then commit**

Run: `mvn test`. Expected: BUILD SUCCESS.

```bash
git add src/main/java/io/github/baevkir/sessionbot/internal/ConversationState.java \
  src/main/java/io/github/baevkir/sessionbot/internal/GroupChats.java \
  src/main/java/io/github/baevkir/sessionbot/internal/DispatcherBotCommand.java \
  src/test/java/io/github/baevkir/sessionbot/internal/ConversationStateTest.java \
  src/test/java/io/github/baevkir/sessionbot/internal/GroupChatsTest.java \
  src/test/java/io/github/baevkir/sessionbot/internal/KeptMessagesTest.java
git commit -m "feat: kept prompts and the conversation's card (#140)"
```

---

### Task 2: The prompt mode of `ResponseExecutor`

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/MessageScreenSender.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/ResponseExecutor.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/GroupChats.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java` (`dispatchCommand` uses
  `asPromptOf`)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/ResponseExecutorTest.java` (new `@Nested class Prompts`)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/GroupChatsTest.java`

**Interfaces:**
- Consumes (Task 1): `addKeptPrompt`, `moveCard`, `isKept`, `ConversationState.cardRefOf` and `cardMessageOf`.
- Produces:
  - `GroupChats.asPromptOf(PartialBotApiMethod<?> send, ConversationState conversation)`, package-private static. It
    shapes only a `SendMessage`: in an ephemeral conversation `asPrompt`, else in a group `asGroupPrompt`, else
    nothing. This is exactly what `dispatchCommand` does today, so `dispatchCommand` calls it.
  - `MessageScreenSender`:
    - A package-private constructor `(MessageSender, ScreenRenderer, Consumer<PartialBotApiMethod<?>> sends)`. The
      public one passes a no-op.
    - `MessageScreenSender forPrompt(ConversationState conversation)` returns a sender whose `sends` hook is
      `send -> GroupChats.asPromptOf(send, conversation)`. The private `sent` and `sentQuietly`, which every single
      message passes through, call the hook before sending. Albums are not shaped.
    - `record Shown(MessageRef ref, Message sent)` becomes package-private. `sent` is the new message, or `null`
      after an edit.
    - These methods become package-private, each returning where the screen ended up. The public methods delegate
      to them and keep their behaviour:
      - `Flux<Shown> sentScreen(String chatId, ScreenRenderer.Rendered rendered)`: an album gives each of its
        messages.
      - `Flux<Shown> sentEphemeral(CommandContext context, ScreenRenderer.Rendered rendered)`.
      - `Mono<Shown> shownOnCard(CommandContext context, ScreenRenderer.Rendered rendered)`.
      - `Mono<Shown> shownOnCardEphemeral(CommandContext context, ScreenRenderer.Rendered rendered)`.
      - `Mono<Shown> shownOn(CommandContext context, MessageRef card, ScreenRenderer.Rendered rendered)`.
    - `onCard`, `shownOnCard` and `showOnCardEphemeral` read the card through `ConversationState.cardRefOf` /
      `cardMessageOf` instead of the opening card, and so does `ResponseExecutor.deleteCard`.
  - `ResponseExecutor.prompt(Response response, ConversationState conversation)` returns
    `Flux<PartialBotApiMethod<?>>`. It works as `execute`: the screens are rendered first, the toast is emitted, then
    the steps run in order and a failed step is logged. The differences are that the steps run on
    `screens.forPrompt(conversation)`, and each step's outcome is recorded before the next step runs:
    - `Send` / `SendEphemeral`: every sent message → `addQuestionMessage`.
    - `OnCard` / `OnCardEphemeral`: a sent message → `moveCard`; an edit → `addKeptPrompt(ref)`.
    - `Edit` / `Show`: a sent message → `addQuestionMessage`; an edit → `addKeptPrompt(ref)`.
    - `DeleteCard` / `Delete` / `Remove`: nothing.

    One private `call` switch serves both modes, with the sender passed in and a `Publisher<Shown>` returned.
    `execute` ignores what the steps show.

- [ ] **Step 1: Write the failing tests**

In `ResponseExecutorTest`, use the test's own `MessageSender` mock and executor setup. `asking(...)` stands for
`.asking(new AskedParameter("due", 0)).startProgress()`.

```java
@Nested
class Prompts {

    @Test
    void aSentPromptIsRecordedForDeletion() {
        var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 200, "Due?")));

        responses.prompt(Response.send(Screen.of(Text.of("Due?"))), conversation).blockLast();

        assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(200);
        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 200))).isFalse();
    }

    @Test
    void aCardShownByAPromptIsAKeptPrompt() {
        var conversation = asking(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/task")));
        when(sender.edit(any())).thenReturn(Mono.empty());

        responses.prompt(Response.onCard(Screen.of(Text.of("Due?"))), conversation).blockLast();

        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 100))).isTrue();
        assertThat(conversation.asked(MessageRef.chat(CHAT_ID, 100))).isTrue();
        verify(sender, never()).send(any());
    }

    @Test
    void aCardPromptWithoutACardMovesTheCardToItsMessage() {
        var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 500, "Due?")));

        responses.prompt(Response.onCard(Screen.of(Text.of("Due?"))), conversation).blockLast();

        assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT_ID, 500));
        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 500))).isTrue();
    }

    @Test
    void aCardThatCannotShowThePromptIsReplacedByTheNewCard() {
        // a contact: no edit makes one, so card 100 is replaced; stub the removal as MessageScreenSenderTest does
        var conversation = asking(ConversationState.forCommand(Fixtures.buttonCommandWrapper("/task")));
        when(sender.send(any())).thenReturn(Mono.just(Fixtures.message(CHAT_ID, 501, "")));

        responses.prompt(Response.onCard(Screen.contact("+100", "Ann")), conversation).blockLast();

        assertThat(conversation.getCardRef()).contains(MessageRef.chat(CHAT_ID, 501));
    }

    @Test
    void theCommandsOwnResultShowsOnTheMovedCard() {
        var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
        conversation.moveCard(Fixtures.message(CHAT_ID, 500, "Due?"));
        when(sender.edit(any())).thenReturn(Mono.empty());

        responses.execute(Response.onCard(Screen.of(Text.of("Done"))), conversation).blockLast();

        var edit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).edit(edit.capture());
        assertThat(edit.getValue().getMessageId()).isEqualTo(500);
    }

    @Test
    void aPromptEditingASentPromptLeavesItDeletable() {
        var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
        conversation.addQuestionMessage(Fixtures.message(CHAT_ID, 200, "May"));
        when(sender.edit(any())).thenReturn(Mono.empty());

        responses.prompt(Response.edit(200, Screen.of(Text.of("June"))), conversation).blockLast();

        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 200))).isFalse();
    }

    @Test
    void anEditOfAnotherMessageIsAKeptPrompt() {
        var conversation = asking(ConversationState.forCommand(Fixtures.commandWrapper("/task")));
        when(sender.edit(any())).thenReturn(Mono.empty());

        responses.prompt(Response.edit(300, Screen.of(Text.of("Due?"))), conversation).blockLast();

        assertThat(conversation.isKept(MessageRef.chat(CHAT_ID, 300))).isTrue();
        assertThat(conversation.asked(MessageRef.chat(CHAT_ID, 300))).isTrue();
    }

    @Test
    void everyMessageOfAnAlbumPromptIsDeletable() {
        // sendMediaGroup returns messages 201 and 202
        responses.prompt(Response.send(Screen.album(photo1, photo2)), conversation).blockLast();

        assertThat(conversation.getQuestionMessages()).extracting(Message::getMessageId).containsExactly(201, 202);
    }

    @Test
    void aGroupPromptWithoutButtonsIsAForceReplyToTheMember() {
        var conversation = asking(ConversationState.forCommand(
            Fixtures.wrap(Fixtures.groupMessageUpdate(1, 10, Fixtures.alice(), "/task"))));
        // send returns a group message 200

        responses.prompt(Response.send(Screen.of(Text.of("Due?"))), conversation).blockLast();

        var send = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).send(send.capture());
        assertThat(send.getValue().getReplyMarkup()).isInstanceOf(ForceReplyKeyboard.class);
        assertThat(send.getValue().getReplyParameters().getMessageId()).isEqualTo(10);
    }

    @Test
    void aCommandsOwnSendIsNotShaped() {
        // the same group conversation, through execute
        assertThat(send.getValue().getReplyMarkup()).isNull();
        assertThat(conversation.getQuestionMessages()).isEmpty();
    }
}
```

In `GroupChatsTest`, add:
- `asPromptOfAnEphemeralConversationIsAForceReplyOnly`: a conversation from `groupEphemeralCommandUpdate` and a
  `SendMessage` without markup get a `ForceReplyKeyboard` and no reply parameters.
- `asPromptOfAPrivateChatLeavesTheSendAlone`.

- [ ] **Step 2: Run them and watch them fail**

Run: `mvn test -Dtest='ResponseExecutorTest,GroupChatsTest'`
Expected: compilation fails, since `prompt` and `asPromptOf` are undefined.

- [ ] **Step 3: Implement** as the Interfaces block says.

- [ ] **Step 4: Run them and watch them pass**

Run: `mvn test -Dtest='ResponseExecutorTest,GroupChatsTest,MessageScreenSenderTest,ScreenResultsTest'`
Expected: PASS.

- [ ] **Step 5: Whole suite, then commit**

Run: `mvn test`. Expected: BUILD SUCCESS.

```bash
git add src/main/java/io/github/baevkir/sessionbot/internal/MessageScreenSender.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ResponseExecutor.java \
  src/main/java/io/github/baevkir/sessionbot/internal/GroupChats.java \
  src/main/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandler.java \
  src/test/java/io/github/baevkir/sessionbot/internal/ResponseExecutorTest.java \
  src/test/java/io/github/baevkir/sessionbot/internal/GroupChatsTest.java
git commit -m "feat: a response run as a prompt records what it shows and moves the card (#140)"
```

---

### Task 3: `ScreenParameterRenderer`

**Files:**
- Create: `src/main/java/io/github/baevkir/sessionbot/render/ScreenParameterRenderer.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/annotation/Rendering.java` (`Class<?> type()`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/ParameterDescriptor.java` (`Class<?> rendererType`)
- Create: `src/main/java/io/github/baevkir/sessionbot/internal/RendererChecks.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java`
- Create (test): `src/test/java/io/github/baevkir/sessionbot/internal/ScreenPromptsTest.java`
- Create (test): `src/test/java/io/github/baevkir/sessionbot/internal/RendererChecksTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandlerGroupTest.java`

**Interfaces:**
- Consumes (Task 2): `ResponseExecutor.prompt(Response, ConversationState)`.
- Produces:
  - `public interface ScreenParameterRenderer { Mono<Response> render(ParameterRequest request); }`, marked
    `@FunctionalInterface`, with the javadoc "Prompts for a parameter with a screen; its messages are the prompt."
  - `Rendering.type()` becomes `Class<?>` with default `ParameterRenderer.class`. Its javadoc: "A
    {@link ParameterRenderer} or {@link ScreenParameterRenderer} bean type."
  - `RendererChecks.check(String commandId, MethodDescriptor method)`, package-private static. It is called in
    `CommandsDispatcher.checked` next to each `RecordChecks.check`, so it covers `@BotCommand`, `@OnCommand` and
    `@OnCallback` alike. For each answer parameter (`getAnswerParameters()`) whose `rendererType` is not
    `ParameterRenderer.class` and is assignable to neither interface, it throws `IllegalStateException`:
    `"Command '" + commandId + "', method " + method.getMethod().getName() + ": parameter '" + name + "' names "
    + type.getName() + " in @Rendering(type), which is neither a ParameterRenderer nor a ScreenParameterRenderer"`.
  - `CommandsDispatcher.invoke(...)` (both overloads) and `reask(...)` take `ConversationState` instead of
    `CommandContext`. Every caller already passes one.
  - `getRenderer(ParameterDescriptor)` returns `Object`:
    - with a `type`: `getBean(type)`;
    - else: `getBean(name)`, untyped.
  - `prompt(...)` then dispatches on the renderer: a `ScreenParameterRenderer` first, so a renderer of both
    interfaces is used as a screen one.
    - A screen renderer → `Flux.from(renderer.render(request)).concatMap(response ->
      responseExecutor.prompt(response, conversation))`.
    - A `ParameterRenderer` → as today.
    - Anything else → `IllegalStateException` naming the bean, the parameter and the command.

    The screen path's errors that are not already `BotCommandException`s map to
    `new BotCommandException(conversation, error)`, as the invocation's do.
  - In the dispatcher's constructor that takes `resolveBeans`: when it is true and the context contains a bean named
    `defaultParameterRenderer`, resolve that bean as `getBean("defaultParameterRenderer", ParameterRenderer.class)`.
    A bean of another type then fails startup. The "options … not supported" prompt keeps using it.

- [ ] **Step 1: Write the failing tests**

Create `ScreenPromptsTest`, set up as `ScreenResultsTest`: a mocked `MessageSender` and `MessageExecutor`, a
`ResponseExecutor` bean, and the handler built the same way. Collect `DeleteMessage`s from the executor's
invocations, as `ScreenResultsTest.answers()` collects answers. Fixtures:
- `@BotCommand(value = "task", hidden = true) TaskCommand` has `@CommandMethod(arguments = "{due}")
  Response due(@Parameter(value = "due", rendering = @Rendering(name = "dueRenderer")) String due)`, which returns
  `Response.onCard(Screen.of(Text.of("Due " + due)))`.
- `@BotCommand(value = "count", hidden = true) CountCommand` takes an `Integer count` with the same renderer.
- `@BotCommand(value = "sent", hidden = true) SentCommand` takes `@Rendering(type = SentRenderer.class)`.
- `@BotCommand(value = "both", hidden = true) BothCommand` takes `@Rendering(type = BothRenderer.class)`.
- The `dueRenderer` bean returns `Response.onCard(Screen.of(Text.trusted(request.getText())).row(Button.data("Today",
  CommandBuilder.create().addAnswer("today").build())))`.
- `SentRenderer` returns the same screen through `Response.send`.
- `BothRenderer` implements both interfaces. Its `ParameterRenderer.render` returns a `SendMessage` with the text
  "plain".

Tests:
- `aScreenPromptShowsOnTheCardTheConversationWasOpenedFrom`: run `buttonCommandWrapper("/task")`. Expect one
  `EditMessageText` on 100 whose text holds `'due'`, and no `sender.send`.
- `anAnswerTappedOnTheCardRunsTheCommandOnTheSameCard`: run `/task`, then `answerWrapper(2, 100, "today")`. The last
  edit is on 100 with text "Due today", and there is no `DeleteMessage` for 100.
- `aTypedCommandsCardPromptBecomesTheCard`: run `commandWrapper("/task")`, with `sender.send` returning message 500,
  then `answerWrapper(2, 500, "today")`. The last edit is on 500 with "Due today", and there is no `DeleteMessage`
  for 500.
- `aPromptSentAsANewMessageIsDeletedAtTheEnd`: run `/sent`, with `send` returning 501, then
  `answerWrapper(2, 501, "today")`. Expect a `DeleteMessage` for 501.
- `aRejectedAnswerIsAskedAgainOnTheCard`: run `buttonCommandWrapper("/count")`, then `answerWrapper(2, 100, "abc")`.
  The second edit on 100 holds "Please enter a valid value".
- `aRendererOfBothInterfacesPromptsWithAScreen`: run `buttonCommandWrapper("/both")`. Expect an edit on 100, and the
  executor never executes a `SendMessage` with the text "plain".
- `aScreenPromptThatFailsToRenderIsTheCommandsError`: process a command, at the `DispatcherBotCommand` level, whose
  renderer returns `Response.send(Screen.of(Text.of("")))`. `Flux.from(command.process(conversation)).blockLast()`
  throws a `BotCommandException`.

`RendererChecksTest`:
- `aRenderingTypeThatIsNoRendererFailsStartup`: `new CommandsDispatcher(new WrongTypeCommand(), context)` throws an
  `IllegalStateException` whose message contains "Command 'wrong', method due", "parameter 'due'" and
  "java.lang.String". `WrongTypeCommand` takes `@Rendering(type = String.class)`.
- `aDefaultParameterRendererThatIsNoParameterRendererFailsStartup`: in a context whose `defaultParameterRenderer` is
  a `ScreenParameterRenderer`, `new CommandsDispatcher(new TaskLikeCommand(), context)` throws
  `BeanNotOfRequiredTypeException`.
- `withoutResolvingBeansTheDefaultRendererIsNotLookedUp`: `new CommandsDispatcher(new TaskLikeCommand(), context,
  false)` does not throw.

In `TelegramUpdateHandlerGroupTest`, with its harness, add `TaskCommand`, its `dueRenderer` and a `ResponseExecutor`
over the test's sender, then add `anotherMembersTapOnACardPromptIsNotTheirs`:
- Alice opens the command with `groupTapUpdate(1, 100, alice, "/task")`, and the prompt is shown on card 100.
- Bob sends `groupTapUpdate(2, 100, bob, "today")`.
- Bob's tap is answered with "This question is for another member", and no edit shows "Due today".

- [ ] **Step 2: Run them and watch them fail**

Run: `mvn test -Dtest='ScreenPromptsTest,RendererChecksTest,TelegramUpdateHandlerGroupTest'`
Expected: compilation fails, since `ScreenParameterRenderer` is undefined and `@Rendering(type)` refuses
`ScreenParameterRenderer` classes.

- [ ] **Step 3: Implement** as the Interfaces block says.

- [ ] **Step 4: Run them and watch them pass**

Run: `mvn test -Dtest='ScreenPromptsTest,RendererChecksTest,TelegramUpdateHandlerGroupTest,CommandsDispatcherTest'`
Expected: PASS.

- [ ] **Step 5: Whole suite, then commit**

Run: `mvn test`. Expected: BUILD SUCCESS.

```bash
git add src/main/java/io/github/baevkir/sessionbot/render/ScreenParameterRenderer.java \
  src/main/java/io/github/baevkir/sessionbot/annotation/Rendering.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ParameterDescriptor.java \
  src/main/java/io/github/baevkir/sessionbot/internal/RendererChecks.java \
  src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java \
  src/test/java/io/github/baevkir/sessionbot/internal/ScreenPromptsTest.java \
  src/test/java/io/github/baevkir/sessionbot/internal/RendererChecksTest.java \
  src/test/java/io/github/baevkir/sessionbot/internal/TelegramUpdateHandlerGroupTest.java
git commit -m "feat: parameter renderers that return a screen (#140)"
```

---

### Task 4: Docs

**Files:**
- Modify: `README.md`: add a "### Prompts as screens" section after "### Answers by position", inside "## Parameters".
- Modify: `CHANGELOG.md`, under `## 0.10.0 — unreleased`.
- Modify: `CLAUDE.md`, in "Parameter renderers" and in the `ConversationState` paragraph of "Core processing flow".

- [ ] **Step 1: README.** Adapt the spec's "What a bot writes" example. Then give, in a few sentences each:
  - choosing a renderer through `@Rendering(name/type)`;
  - every step allowed, and every message a step shows is a prompt;
  - the card: kept, and moved by a prompt's `onCard` when it has to send;
  - in a group, a text prompt sent anew gets a `ForceReply` and a reply;
  - the default renderer stays a `ParameterRenderer`.
- [ ] **Step 2: CHANGELOG.**
  - Added: "Parameter renderers that return a screen (#140)." Follow it with one paragraph on
    `ScreenParameterRenderer`, the kept card and the moving card.
  - Changed: "`@Rendering(type)` accepts any class: a `ParameterRenderer` or a `ScreenParameterRenderer`; another
    type fails startup."
- [ ] **Step 3: CLAUDE.md.**
  - "Parameter renderers": `ScreenParameterRenderer`, resolution, `ResponseExecutor.prompt`, and the recording rules.
  - `ConversationState`: kept prompts, `getCardRef`, the card moving only through a prompt's `onCard`, and kept refs
    left out of every delete at the end.
- [ ] **Step 4: Verify and commit.**

Run: `mvn test`. Expected: BUILD SUCCESS (docs only; the suite confirms nothing else moved).

```bash
git add README.md CHANGELOG.md CLAUDE.md
git commit -m "docs: parameter renderers that return a screen in the README, CHANGELOG and CLAUDE.md"
```
