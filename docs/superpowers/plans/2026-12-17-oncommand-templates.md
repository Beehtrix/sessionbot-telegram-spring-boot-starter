# `@OnCommand` templates Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `@OnCommand` takes an optional `@CommandMethod`-style template and a named `@CommandFallback`, so it covers
every command; `@BotCommand` and `@CommandMethod` are deprecated for removal in 0.12.0 (#144).

**Architecture:** `MethodMatcher.forCommand` uses a method's `arguments` as its template when given, else the generated
one, so `MethodMatcher`, `TemplateChecks` and `CommandsDispatcher` work unchanged. `MethodCommand.process` drops
answers no template matches, unless the command has a fallback. `HandlerMethods` finds `@CommandFallback("name")` on
the bean beside its `@OnCommand` methods.

**Tech Stack:** Java 25, Spring Boot 4.1, Reactor, JUnit 5, AssertJ, Maven.

**Spec:** `docs/superpowers/specs/2026-12-17-oncommand-templates-design.md`

## Global Constraints

- The build fails on any compiler warning (`showDeprecation` + `failOnWarning`), deprecations and removals included.
- Existing `@OnCommand` and `@BotCommand` commands behave exactly as before. Every existing test passes unchanged,
  apart from the `@SuppressWarnings("removal")` Task 3 adds.
- Code style from CLAUDE.md:
  - no one-letter identifiers;
  - class members ordered public first;
  - javadoc of a sentence or two.
- Commits:
  - no AI attribution;
  - never stage `target/`, `.idea/` or `.DS_Store`;
  - `git add` every new file.
- Run tests: `mvn -q test -Dtest=<Classes>` per step; the whole suite `mvn -q test` at the end of each task.

## Review Focus

1. A typed command with a branch (`/order buy`) arrives as one answer `buy` and asks the branch's parameter;
   `/order buy milk` is one answer `buy milk`, matches nothing and starts afresh. This is a spec non-goal, but the
   reviewer should confirm it reads sensibly. Pinned in Task 1 (`aTypedBranchAsksItsParameter`).
2. A `#at` button that changes a literal mid-conversation moves to the new branch (`CommandsDispatcher.branch`) for
   `@OnCommand` as for `@BotCommand`. Pinned in Task 1 (`aChangedLiteralMovesToItsBranch`).
3. A mistake in an `@OnCommand` template fails an offline context (no token) as it fails online. Pinned in Task 1
   (`OfflineCommandChecksTest.aBadOnCommandTemplateFailsWithoutAToken`).
4. A named fallback on a proxied bean runs through the proxy. Pinned in Task 2 (`aNamedFallbackRunsThroughTheProxy`).
5. A `@Form` record in a branch behind a literal. Its fields' positions start after the literal; the form code reads
   positions from `placeholderIndexes`. Pinned in Task 1 (`FormsTest.aFormBehindALiteralShowsItsFields`).

---

### Task 0: Commit the design and the plan

- [ ] `git add docs/superpowers/specs/2026-12-17-oncommand-templates-design.md docs/superpowers/plans/2026-12-17-oncommand-templates.md`
  then `git commit -m "docs: design and plan for @OnCommand templates (#144)"`.

### Task 1: `@OnCommand(arguments = …)`

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/annotation/OnCommand.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/MethodMatcher.java` (`forCommand`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/OnCommandChecks.java` (`checkParameterCounts`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/MethodCommand.java` (`process`, drop `mostParameters`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/DispatcherBotCommand.java`
- Create: `src/test/java/io/github/baevkir/sessionbot/internal/OnCommandTemplatesTest.java`
- Modify: `src/test/java/io/github/baevkir/sessionbot/internal/OnCommandChecksTest.java`
- Modify: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/OfflineCommandChecksTest.java`
- Modify: `src/test/java/io/github/baevkir/sessionbot/internal/FormsTest.java`
- Docs: `CHANGELOG.md` (0.11.0 → Added), `CLAUDE.md` (the `@OnCommand` bullet under "Command dispatch")

**Interfaces:**
- Produces:
  - `OnCommand.arguments()`: `String`, default `""`;
  - `CommandsDispatcher.matches(List<String> answers)`: `boolean`, whether a template matches, the fallback aside;
  - `DispatcherBotCommand.dispatcher()`: a `protected` accessor returning `CommandsDispatcher`.

- [ ] **Step 1: Write the failing tests.**

  `OnCommandTemplatesTest` sets up as `MethodCommandTest` does. It has the same `command(bean, name)`, `process`
  and `texts` helpers, and builds `MethodCommand`s from nested beans:

  ```java
  public static class OrderCommands {
      @OnCommand(value = "order", description = "Orders")
      public SendMessage menu(String chatId) { return reply(chatId, "menu"); }
      @OnCommand(value = "order", arguments = "buy&{product}")
      public SendMessage buy(@Parameter("product") String product, String chatId) { return reply(chatId, "buy:" + product); }
      @OnCommand(value = "order", arguments = "deliver&{street}&{note}")
      public SendMessage deliver(Delivery delivery, String chatId) { return reply(chatId, "deliver:" + delivery.street() + "/" + delivery.note()); }
      @OnCommand("order")
      public SendMessage note(@Parameter("text") String text, String chatId) { return reply(chatId, "note:" + text); }
  }
  public record Delivery(String street, String note) {}
  public static class ShipCommands {                        // only literal templates, no method for no answers
      @OnCommand(value = "ship", description = "Ship", arguments = "fast&{id}")
      public SendMessage fast(@Parameter("id") String id, String chatId) { return reply(chatId, "fast:" + id); }
      @OnCommand(value = "ship", arguments = "slow")
      public SendMessage slow(String chatId) { return reply(chatId, "slow"); }
  }
  ```

  The tests, each asserting `texts(process(...))`:

  | Test | Updates | Expected |
  |---|---|---|
  | `aLiteralPicksItsBranch` | `buttonCommandWrapper("/order?buy&milk")` | `containsExactly("buy:milk")` |
  | `aBranchAsksItsMissingParameter` | `/order?buy`, then `messageUpdate(2, CHAT_ID, 101, "milk")` | first step: state `progress` and no text starting `buy:`; then `containsExactly("buy:milk")` |
  | `aTypedBranchAsksItsParameter` | `commandWrapper("/order buy")`, then typed `milk` | as above |
  | `theCommandAloneRunsTheMethodWithoutAnswers` | `/order` | `containsExactly("menu")` |
  | `aRecordBranchIsBuilt` | `/order?deliver&Main&home` | `containsExactly("deliver:Main/home")` |
  | `aMethodWithoutArgumentsKeepsItsGeneratedTemplate` | `/order?hello` | `containsExactly("note:hello")` |
  | `answersNoTemplateMatchesStartTheCommandAfresh` | `/order?sell&x` and `/order?buy&milk&extra` | each `containsExactly("menu")` |
  | `aLiteralOnlyCommandTakesTheBranchTypedAfterItsPrompt` | `/ship`, then typed `slow` | first step: state `progress`; then `containsExactly("slow")` |
  | `aChangedLiteralMovesToItsBranch` | `/order?buy`, then `answerWrapper(2, 1001, CommandBuilder.create().addAnswer("deliver").at(0).build())`, then typed `Main`, then typed `home` | the tap and `Main` steps each leave `progress` with no `buy:` or `deliver:` text; the last step is `containsExactly("deliver:Main/home")` |

  `OnCommandChecksTest`, through its `assertFails(bean, name, fragments…)`:
  - `aTemplateWithoutAParametersPlaceholderFails`: `@OnCommand(value = "x", arguments = "buy") buy(@Parameter("product") String product)`.
    Fragments: `"buy"`, `"{product}"`.
  - `aRecordWhoseComponentsTheTemplateLacksFails`: `arguments = "deliver"` with `Delivery`. Fragments: `"deliver"`,
    `"{street}"`.
  - `twoTemplatesThatTieFail`: `arguments = "x&{a}"` and `arguments = "{b}&y"`. Fragment: `"equally"`.
  - `theSameTemplateTwiceFails`: two methods with `arguments = "buy&{product}"`. Fragment:
    `"both have the template 'buy&{product}'"`.
  - `templatedMethodsMayShareAParameterCount`: `buy&{product}` and `sell&{product}` build without failure.

  `OfflineCommandChecksTest.aBadOnCommandTemplateFailsWithoutAToken` uses the offline runner with a bean whose
  `@OnCommand(value = "x", arguments = "buy")` takes `@Parameter("product")`. It asserts that the context fails and
  the failure contains `"{product}"`.

  `FormsTest.aFormBehindALiteralShowsItsFields` registers a fixture bean as `OnTaskCommands` is registered. The bean
  has `@OnCommand(value = "drop", description = "Drop", arguments = "deliver&{street}&{note}") drop(DropForm form,
  String chatId)`, which replies `"drop:" + street + "/" + note`; `DropForm` is `@Form record DropForm(String street,
  String note)`. `run(...)` takes three updates: `/drop?deliver`, a reply `Main` to the first prompt and a reply
  `home` to the second. The first step sends two prompts, one per field, and the run ends with
  `send: drop:Main/home`.

- [ ] **Step 2: Run them.** `mvn -q test -Dtest='OnCommandTemplatesTest,OnCommandChecksTest,OfflineCommandChecksTest,FormsTest'`.
  Expected: FAIL at compilation, since `arguments` does not exist.

- [ ] **Step 3: Implement.**
  - **`OnCommand.arguments()`.** Javadoc: "The template, in `@CommandMethod`'s syntax: literals and `{placeholder}`s
    joined by `&`. Empty: one placeholder per `@Parameter`, in declaration order." Also replace the class javadoc's
    "told apart by their number of `@Parameter`s" with "matched by their templates".
  - **`MethodMatcher.forCommand`.**
    - A method whose `MethodCommand.declaration(method).arguments()` has text goes through `describe(bean, method,
      arguments)`; any other method through `generated(bean, method, 0)`.
    - A template string already in the map throws `IllegalStateException`:
      `"<Bean>.<first> and <Bean>.<second> (@OnCommand /<name>) both have the template '<template>'; give each method its own"`.
      `forCommand` takes the name for this: `forCommand(Object bean, String name, List<Method> methods)`.
  - **`OnCommandChecks.checkParameterCounts`.** Counts only the methods whose `arguments` is empty.
  - **`CommandsDispatcher.matches(answers)`.** Returns `methodMatcher.matching(answers).isPresent()`.
  - **`MethodCommand.process`.** Drops the answers when `getCommittedAnswers()` is not empty and
    `!dispatcher().matches(committed)`. Remove `mostParameters` and `parameterCount`, and update the class javadoc to
    "answers no template matches".

- [ ] **Step 4: Run them.** Same command. Expected: PASS. If `aLiteralOnlyCommandTakesTheBranchTypedAfterItsPrompt`
  or `aChangedLiteralMovesToItsBranch` fails for a reason other than the drop rule, that is a finding. Debug it; do
  not loosen the assertion.

- [ ] **Step 5: Docs.**
  - CHANGELOG `## 0.11.0`, `### Added`: "`@OnCommand(arguments = …)` takes a template in `@CommandMethod`'s syntax
    (#144), so a command's methods can be branches picked by a literal (`buy&{product}`, `deliver`). A method without
    it keeps the template made from its `@Parameter`s. Answers no template matches start the command afresh."
  - CLAUDE.md, the `@OnCommand` bullet: methods are matched by their templates (`arguments`, else one placeholder
    per `@Parameter`). `MethodCommand.process` drops committed answers no template matches. The count check covers
    only the methods without `arguments`.

- [ ] **Step 6: Suite and commit.** `mvn -q test`. Expected: all pass. Then
  `git add` the new test and every modified file, and commit
  `git commit -m "feat: @OnCommand takes a template, as @CommandMethod does (#144)"`.

### Task 2: `@CommandFallback("name")`

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/annotation/CommandFallback.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/HandlerMethods.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/OnCommandChecks.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/MethodCommand.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java` (`forCommand`, `hasFallback`)
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/MethodMatcher.java` (`forCommand`, `create`'s fallback)
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/OnCommandTemplatesTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/OnCommandHandlersTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/internal/CommandFallbackTest.java`
- Docs: `CHANGELOG.md`, `CLAUDE.md`

**Interfaces:**
- Consumes: `CommandsDispatcher.matches`, `DispatcherBotCommand.dispatcher()` (Task 1).
- Produces:
  - `CommandFallback.value()`: `String`, default `""`;
  - `MethodCommand(Object bean, String name, List<Method> methods, Method fallback, ApplicationContext applicationContext, boolean resolveBeans)`,
    where `fallback` may be `null`. The existing five-argument constructor delegates with `null`;
  - `CommandsDispatcher.forCommand(..., List<Method> methods, Method fallback, ApplicationContext, boolean)`;
  - `MethodMatcher.forCommand(Object bean, String name, List<Method> methods, Method fallback)`;
  - `CommandsDispatcher.hasFallback()`: `boolean`;
  - `OnCommandChecks.fallbacks(Class<?> beanType, Set<String> commandNames, Collection<Method> fallbackMethods, String botCommandName)`
    returns `Map<String, Method>`, the named fallbacks by command name. `botCommandName` is `null` when the bean is
    no `@BotCommand`.

- [ ] **Step 1: Write the failing tests.**

  In `OnCommandTemplatesTest`, a nested `OrderWithFallback` has `order` templates `buy&{product}` (no `""` method)
  and `@CommandFallback("order") stale(CommandContext context, String chatId)`, which replies
  `"stale:" + String.join("&", context.getAnswers())`. The helper passes the bean's fallback.
  - `anOldButtonGoesToTheNamedFallback`: `/order?sell&x` gives `containsExactly("stale:sell&x")`.
  - `aMatchingTemplateWinsOverTheFallback`: `/order?buy&milk` gives `containsExactly("buy:milk")`.

  In `OnCommandHandlersTest`, with the active runner:
  - `aNamedFallbackIsFoundOnTheBean`: `OrderWithFallback` as a bean. `getCommand("order")` on `/order?sell&x`
    replies `stale:sell&x`.
  - `aNamedFallbackRunsThroughTheProxy`: the same bean proxied, as `aProxiedBeanIsFoundAndRunsItsAdvice` does.
    The advice counter is 1.
  - `aFallbackNamingNoCommandOfItsBeanFails`: `@OnCommand("order")` plus `@CommandFallback("orders")`. Fragments:
    `"(@CommandFallback /orders)"`, `"its bean declares no @OnCommand /orders"`.
  - `twoFallbacksForOneCommandFail`: two `@CommandFallback("order")`. Fragments:
    `"are both the @CommandFallback of /order"`.
  - `aNamelessFallbackOnACommandMethodBeanFails`: an `@OnCommand("order")` bean with a nameless
    `@CommandFallback`. Fragment: `"name the @OnCommand it falls back for"`.
  - `aFallbackThatIsAlsoAnOnCallbackFails`. Fragments: `"(@CommandFallback /order)"`, `"it is also a @OnCallback"`.
  - `aBotCommandMayNameItsOwnFallback`: a `@BotCommand("legacy")` class with `@CommandMethod("go")` and
    `@CommandFallback("legacy")`. The context starts, and `/legacy?old` reaches the fallback.

  In `CommandFallbackTest`, `aFallbackNamedForItsOwnBotCommandIsItsFallback` is the same case built as a
  `DispatcherBotCommand`.

- [ ] **Step 2: Run them.** `mvn -q test -Dtest='OnCommandTemplatesTest,OnCommandHandlersTest,CommandFallbackTest'`.
  Expected: FAIL at compilation, since `CommandFallback` has no `value`.

- [ ] **Step 3: Implement.**
  - **`CommandFallback.value()`.** Javadoc: "The `@OnCommand` this method falls back for, declared on the same bean.
    Empty: the `@BotCommand` class it is on, a form removed with `@BotCommand` in 0.12.0."
  - **`HandlerMethods`.**
    - Add `CommandFallback.class` to the `isCandidateClass` list.
    - Select the bean's fallback methods with `MethodIntrospector`, as for `@OnCallback`, and skip a bean only when
      all three maps are empty.
    - Call `OnCommandChecks.fallbacks(userType, byName.keySet(), fallbackMethods, botCommandName)`, then pass
      `fallbacks.get(name)` to each `MethodCommand`.
  - **`OnCommandChecks.fallbacks`.** Messages use `misdeclared`'s shape, with `(@CommandFallback /name)` in place of
    `(@OnCommand /name)`:
    - A named fallback that is not a key of `commandNames` and is not equal to `botCommandName` fails with
      "its bean declares no @OnCommand /<name>".
    - A fallback named for its own `@BotCommand` is left out of the map, since the `@BotCommand` takes it.
    - Two fallbacks for one name fail: `"<Bean>.<m1> and <Bean>.<m2> are both the @CommandFallback of /<name>; a command has at most one"`.
    - A nameless fallback, when `commandNames` is not empty and `botCommandName` is `null`, fails with
      "name the @OnCommand it falls back for, e.g. @CommandFallback(\"<first name>\")".
    - A nameless fallback in any other case is left alone.
    - A fallback that is also an `@OnCallback` or a `@CommandMethod` fails with "it is also a @<Role>; a method has
      one role". `@OnCommand` with `@CommandFallback` already fails in `checkRole`.
  - **The fallback reaches `MethodMatcher`.** It goes through `MethodCommand`, then `CommandsDispatcher.forCommand`,
    then `MethodMatcher.forCommand`, where it becomes `describe(bean, fallback, "")`. `CommandsDispatcher.checked`
    already runs the fallback's record and parameter checks.
  - **`MethodMatcher.create`'s fallback.** It takes only the `@CommandFallback` methods whose `value` is empty or the
    class's own `@BotCommand` value.
  - **`MethodCommand.process`.** The drop condition gains `&& !dispatcher().hasFallback()`.

- [ ] **Step 4: Run them.** Same command. Expected: PASS.

- [ ] **Step 5: Docs.**
  - CHANGELOG Added: "`@CommandFallback("name")` on a method of the bean that declares `@OnCommand("name")` is that
    command's fallback (#144). It gets the calls no template matches, as a `@BotCommand`'s does. A nameless one
    still belongs to the `@BotCommand` class it is on."
  - CLAUDE.md, the `@CommandFallback` bullet: the named form, found by `HandlerMethods` and checked by
    `OnCommandChecks.fallbacks`.

- [ ] **Step 6: Suite and commit.** `mvn -q test`. Expected: all pass. Then
  `git commit -m "feat: @CommandFallback names the @OnCommand it falls back for (#144)"`.

### Task 3: Deprecate `@BotCommand` and `@CommandMethod`

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/annotation/BotCommand.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/annotation/CommandMethod.java`
- Modify: every main and test file the compiler names (about 6 main, 25 test)
- Create: `src/test/java/io/github/baevkir/sessionbot/annotation/DeprecationsTest.java`
- Docs: `CHANGELOG.md` (new `### Deprecated`), `CLAUDE.md`

- [ ] **Step 1: Write the failing test.** `DeprecationsTest`:
  - `botCommandAndCommandMethodAreDeprecatedForRemoval`: for each of `BotCommand.class` and
    `CommandMethod.class`, `getAnnotation(Deprecated.class)` has `since()` `"0.11.0"` and `forRemoval()` `true`.
  - `onCommandAndCommandFallbackAreNotDeprecated`: `OnCommand.class` and `CommandFallback.class` carry no
    `@Deprecated`.

- [ ] **Step 2: Run it.** `mvn -q test -Dtest=DeprecationsTest`. Expected: FAIL on the first test.

- [ ] **Step 3: Deprecate.**
  - Add `@Deprecated(since = "0.11.0", forRemoval = true)` to both annotations.
  - Add a `@deprecated` javadoc line to each:
    - `BotCommand`: "Use `@OnCommand` on a bean method; removed in 0.12.0."
    - `CommandMethod`: "Use `@OnCommand(value = …, arguments = …)`; removed in 0.12.0."

- [ ] **Step 4: Compile and see what warns.** Run `mvn -q test-compile`. Expected: FAIL with `removal` warnings.
  Add `@SuppressWarnings("removal")`:
  - in main code, at the narrowest scope that covers each warning: a method or a field, else the class;
  - in test classes and fixtures, at class level.

  Repeat until `mvn -q test-compile` passes. A suppression that the compiler does not ask for is an error in this
  step.

- [ ] **Step 5: Run.** `mvn -q test -Dtest=DeprecationsTest`. Expected: PASS.

- [ ] **Step 6: Docs.**
  - CHANGELOG `### Deprecated`, after Added:

    > `@BotCommand` and `@CommandMethod`, to be removed in 0.12.0 (#166). Use `@OnCommand` instead.
    >
    > To move a command, make the class a `@Component`, and turn each `@CommandMethod(arguments = "…")` into
    > `@OnCommand(value = "name", arguments = "…")`. The description goes on one method; `hidden` and `ephemeral` go
    > on every method. `@Guarded` stays on the class, and `@CommandFallback` becomes `@CommandFallback("name")`.
    >
    > The templates stay the same, so buttons already in chats keep working. In the menu, the command moves after
    > the remaining `@BotCommand`s.

  - CLAUDE.md:
    - mark `@BotCommand` and `@CommandMethod` as deprecated in "Command dispatch";
    - note the `@SuppressWarnings("removal")` that #166 removes.

- [ ] **Step 7: Suite and commit.** `mvn -q test`. Expected: all pass, with no warnings. Then
  `git commit -m "feat: deprecate @BotCommand and @CommandMethod for removal in 0.12.0 (#144)"`.

### Task 4: README on `@OnCommand`, #166

**Files:**
- Modify: `README.md`
- GitHub: issue #166's body

- [ ] **Step 1: Move the README's examples to `@OnCommand`.** Change "Quick start", "Parameters" and the sections
  after it ("Choices", "Dates and times", "Parameter records", "Answers by position", "Command guards", "Private
  commands and screens"): every `@BotCommand` class with `@CommandMethod`s becomes a `@Component` with `@OnCommand`
  methods, keeping each example's templates and behaviour.

- [ ] **Step 2: Fold "Commands as methods" into the main text.** Its overload rules stay. Add the following to it:
  - **Templates:** `arguments`; mixing methods with and without it; a template names every `@Parameter` and record
    component.
  - **When no template matches:** what happens with a fallback and without one, and empty answers.
  - **The named fallback.** This replaces the `@CommandFallback` paragraph in "Parameters".
  - **Startup failures:** the new ones from Tasks 1 and 2.

- [ ] **Step 3: Add "Migrating from `@BotCommand`".** A short section with the CHANGELOG's migration steps and one
  before/after example. Wherever the README still names `@BotCommand`, add a "deprecated, see Migrating" note.

- [ ] **Step 4: Check the README.** Check:
  - `grep -n "@BotCommand\|@CommandMethod" README.md` shows only the migration section and the deprecated notes;
  - every Java block still reads as compilable, with imports implied as elsewhere in the README.

- [ ] **Step 5: Update #166.** Edit the issue body (`gh issue edit 166 --body-file …`):
  - `@CommandFallback` stays, and its `value` becomes required in 0.12.0;
  - the nameless form goes;
  - the `@SuppressWarnings("removal")` from Task 3 go too.

  Also change the issue title to "Remove @BotCommand and @CommandMethod".

- [ ] **Step 6: Commit.** `git commit -m "docs: README on @OnCommand, migrating from @BotCommand (#144)"`.
