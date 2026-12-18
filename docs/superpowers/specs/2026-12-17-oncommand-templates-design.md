# One annotation for every command: `@OnCommand` templates

Date: 2026-12-17 · Status: for the owner's approval · Milestone 0.11.0 · Issue #144 (removal: #166, 0.12.0)

## Intent

Two annotations make commands today. `@OnCommand` (#69) makes a command of methods on any bean, told apart by their
number of `@Parameter`s. A command whose branches are picked by a literal answer (`/order?buy&{product}`,
`/order?deliver`) still needs a `@BotCommand` class with `@CommandMethod` templates. This change lets `@OnCommand`
take a template too, so it covers every command. `@BotCommand` and `@CommandMethod` are then deprecated in 0.11.0 and
removed in 0.12.0 (#166), one release later, as CLAUDE.md asks of API before 1.0.

```java
@Component
@Guarded(ShopOnly.class)
public class OrderCommands {

    @OnCommand(value = "order", description = "Orders")
    public Screen menu() { ... }                                   // /order

    @OnCommand(value = "order", arguments = "buy&{product}")
    public Screen buy(@Parameter("product") String product) { ... }

    @OnCommand(value = "order", arguments = "deliver&{street}&{when}")
    public Screen deliver(Delivery delivery) { ... }               // record Delivery(String street, LocalDate when)

    @CommandFallback("order")                                      // no template matches, e.g. an old button
    public Screen stale(CommandContext context) { ... }
}
```

## Decided by the owner

- **One annotation.** `@OnCommand` gets an optional template in `@CommandMethod`'s syntax. Once it lands,
  `@BotCommand` and `@CommandMethod` are deprecated in 0.11.0. Removal is #166 in milestone 0.12.0, not the end of
  0.11.0, so every published release warns before anything is gone.
- **The fallback, option A.** `@CommandFallback` stays and takes the command's name: `@CommandFallback("order")` on
  a method of the bean that declares `@OnCommand("order")`. It is not deprecated. Only its nameless form, which
  belongs to a `@BotCommand` class, goes with `@BotCommand` in 0.12.0.
- **No flags in the annotation.** `@OnCommand(fallback = true)` is rejected, as `form = true` was for #142.

## Approaches

The fallback:

- **A, picked.** `@CommandFallback("order")`, the annotation takes a name. There is no new annotation and no flag. The
  fallback still reads the old answers through `getAnswers()`, as #110 wanted. Migrating is a rename.
- **B, no fallback for `@OnCommand`.** Answers no template matches would be dropped and the command started afresh;
  with #143, `/order` would then offer its branches. This is simpler, but a bot could no longer handle an old
  button's answers itself.
- **C, `@OnCommand(fallback = true)`.** A flag; rejected.

Build: there is one sensible way. `MethodMatcher.forCommand` already gives each `@OnCommand` method a template, a
generated one. It now takes the method's `arguments` when given. From there `MethodMatcher`, `TemplateChecks`,
`CommandsDispatcher` and `MethodCommand` work as they already do for `@CommandMethod`. A separate code path for
templated `@OnCommand` methods would duplicate matching that already exists.

## Behaviour

### Declaring

- `@OnCommand` gets `String arguments() default ""`, in `@CommandMethod`'s syntax: `&`-separated literals and
  `{placeholder}`s. A method without it, or with it empty, keeps the template generated from its `@Parameter`s
  (`{a}&{b}`), so every `@OnCommand` method in a bot today works unchanged.
- A template names every `@Parameter` and every component of a parameter record, as a `@CommandMethod` template
  does; nothing is added to it. A `@CommandMethod` therefore moves with its template unchanged, and the buttons
  made for it keep working.
- One command may mix methods with and without `arguments`. A literal scores 10 and a placeholder −1, so a template
  with a literal wins over a generated one wherever both match.
- Startup checks, for all of a command's methods:
  - `TemplateChecks`: every `@Parameter`, and every component of a parameter record, needs its placeholder. A
    placeholder without one is a slot read from `getAnswers()`. No two methods may tie.
  - Two methods with the same template string fail, as `@CommandMethod` does today.
  - Everything `OnCommandChecks` checks today.
- `OnCommandChecks`' rule "no two methods with the same number of `@Parameter`s" now covers only the methods without
  `arguments`. Among those it is the clearer message for a tie that `TemplateChecks` would also catch.

### When no template matches

The check stays where today's `@OnCommand` rule is: at the start of each step, in `MethodCommand.process`, on the
answers written before the update's own (`getCommittedAnswers()`), and only when there are some.

- With a fallback, the fallback runs, and the answers stay as sent.
- Without one, the earlier answers are dropped and the command runs as `/name` would, with the update's own
  answers: after a wrong answer, the branch typed next is taken (changed after the final review). This widens
  today's rule, which drops the answers when there are more of them than the most `@Parameter`s. A generated template
  matches any answers up to its length, so for a command without `arguments` the new test gives exactly today's
  result. Literals add the other way of matching nothing: a value no template has at that position.
- Empty answers are never dropped. A command with only literal templates and no `""` method matches nothing with
  them, and the branch a person types after its prompt has to reach `place`.
- `/name` with no matching method (only literal templates and no `""` method) answers as a `@BotCommand` does today,
  with the "options … not supported" prompt. An old button such as `/order?sell` ends there too, after its answers
  are dropped, so the prompt names no options. #143 later turns that prompt into the branches as buttons.
- Inside a conversation, an answer that leads to no template in its own step, such as a `#at` button that changes a
  literal to one no branch has, gets the fallback or the "options … not supported" prompt in that step, as for a
  `@BotCommand`. The next update then starts the command afresh, as today's rule does.

### The fallback

- `@CommandFallback` gets `String value() default ""`.
- **Named:** the fallback of the `@OnCommand` of that name declared on the same bean. `HandlerMethods` finds it in
  the same pass as the `@OnCommand` methods. It is called through the bean, so the bean's proxies apply.
- **Nameless:** the fallback of the `@BotCommand` class it is on, as today. Its javadoc says the nameless form goes
  with `@BotCommand` in 0.12.0, when `value` becomes required.
- Each of these fails startup, naming the method:
  - a named fallback whose bean declares no `@OnCommand` of that name and is not the `@BotCommand` of that name.
    On a `@BotCommand` class, a fallback named after its own command is that class's fallback, so the name can be
    added before the class migrates;
  - two fallbacks for one command;
  - a fallback that is also an `@OnCommand`, a `@CommandMethod` or an `@OnCallback`;
  - a fallback with a `@Parameter` or a parameter record, which `TemplateChecks.checkFallback` and `RecordChecks`
    already refuse;
  - a nameless fallback on a bean that has `@OnCommand` methods and is no `@BotCommand`, which would otherwise be
    silently ignored.

### Deprecation

- `@BotCommand` and `@CommandMethod` get `@Deprecated(since = "0.11.0", forRemoval = true)` and a `@deprecated`
  javadoc line that names the replacement: `@OnCommand` on a bean method, the template in `arguments`.
- The build fails on any warning. The starter's own references therefore carry `@SuppressWarnings("removal")` at
  the narrowest scope, and the test classes and fixtures that declare `@BotCommand` commands carry it at class
  level. #166 removes all of these with the annotations.
- An app's build gets a removal warning for each use. That is the point of the deprecation, and an app compiling
  with `-Werror` suppresses it or migrates.
- Behaviour of `@BotCommand` commands does not change in 0.11.0.

### Migrating a `@BotCommand`

- The class becomes a bean: `@Component`, which `@BotCommand` carried.
- Each `@CommandMethod(arguments = "…")` becomes `@OnCommand(value = "name", arguments = "…")`. The description goes
  on any one method. `hidden` and `ephemeral` go on every method, since `OnCommandChecks` requires them to agree.
- `@Guarded` stays on the class.
- `@CommandFallback` becomes `@CommandFallback("name")`.
- In the menu the command moves from the `@BotCommand` group to the `@OnCommand` group (beans in registration order).
  Old buttons keep working, since the templates are the same.

## Goals, non-goals, anti-goals

- **Goals:** `@OnCommand` covers everything `@BotCommand` + `@CommandMethod` + `@CommandFallback` do; existing
  `@OnCommand` and `@BotCommand` bots run unchanged; deprecation in 0.11.0 with a migration note.
- **Non-goals:** the branches at a fork as buttons (#143); removing anything (#166); `hidden` or `ephemeral`
  declared once per command; a typed command split into several answers (`/order buy milk` stays one answer).
- **Anti-goals:** an existing `@OnCommand` method matched differently; a template mistake that shows only at the
  first call instead of at startup; a fallback silently attached to the wrong command.

## Constraints

- A public library: opt-in, backward compatible. The build fails on any compiler warning, and deprecations count.
- Offline (`SessionBotOfflineAutoConfiguration`), `CommandChecks` builds `@OnCommand` commands as the online start
  does, so the new checks fail an offline context too.
- Callback data is capped at 64 bytes; a template's literals travel in it, as `@CommandMethod`'s do.

## Left to the builder

- How `MethodMatcher.forCommand` reads `arguments` (`MethodCommand.declaration(method).arguments()`) and reuses
  `MethodMatcher.describe`. A duplicate template string must fail before the `LinkedHashMap` keeps only one of them.
- How the fallback reaches `CommandsDispatcher.forCommand` and `MethodMatcher` (today `create` reads it from the
  class), and where its startup checks live (`OnCommandChecks`, beside the rest).
- `MethodCommand.process`'s "drop the answers" test, written as "no template matches and no fallback".
- Docs:
  - README: "Commands as methods" gains templates and the fallback, and becomes the main way. The examples in
    "Quick start", "Parameters" and the sections after it move to `@OnCommand`, and `@BotCommand` gets a short
    deprecated note with the migration.
  - CHANGELOG 0.11.0: Added (templates, named fallback) and a new "Deprecated" section with the migration.
  - CLAUDE.md, the javadoc of `@OnCommand` and `@CommandFallback`.
  - #166's text: `@CommandFallback` stays, its value becomes required.

## Calls made by Claude, for the owner to check

- When no template matches and there is no fallback, the answers are dropped and the command starts afresh, rather
  than showing `@BotCommand`'s "options … not supported" prompt. A mistyped branch therefore starts the command
  again.
- The match is checked at the start of each step on the answers written so far, never when they are empty, as
  today's rule is. Inside a conversation, an answer that matches nothing therefore gets `@BotCommand`'s prompt for
  one step before the next update starts afresh.
- `@CommandFallback("order")` on the `@BotCommand("order")` class is accepted as that class's fallback.
- `forRemoval = true` rather than a plain deprecation: the removal is planned, and javac warns about it even without
  `-Xlint`.
- A nameless `@CommandFallback` on an `@OnCommand` bean that is not a `@BotCommand` fails startup instead of being
  ignored.
- `hidden` and `ephemeral` stay per method, as `@OnCommand` has them today.
- The README moves its examples to `@OnCommand` in 0.11.0, not in 0.12.0.
