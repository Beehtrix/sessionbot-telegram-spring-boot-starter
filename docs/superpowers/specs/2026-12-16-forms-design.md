# Forms: a parameter record asked all at once

Date: 2026-12-16 · Status: for the owner's approval · Milestone 0.10.0 · Issue #142

## Intent

A command asks its missing answers one at a time, in order, so a command with several fields, choices to tap above
all, takes as many round trips. A form shows every missing field at once, each in its own message: the person answers
them in any order and may change an answer until the command runs. Today's prompts are reused as they are; the
layout on one card is #158.

## What a person sees

```
/task
Please provide the field 'Title'.                         ← a text field, no buttons
Please provide the field 'Assignee'.  [Mom][Dad][All]
Due (Format: 2026-12-16)  [Today][Tomorrow][In 2 days] … [Skip]
```

Taps Dad, then types "Buy milk" without replying to anything:

```
Title: Buy milk  [Change]
Assignee: Dad    [Change]
Due (Format: 2026-12-16)  [Today][Tomorrow][In 2 days] … [Skip]
```

Taps Skip: every field is answered or skipped, so the command runs, and the conversation's messages are deleted as
today.

## Decided by the owner

- **Layout:** each field in its own message. The one-card layout is #158 (0.11.0).
- **Opt-in:** `@Form` on a parameter record (#138). A flag on `@BotCommand` / `@OnCommand` was rejected as an
  anti-pattern: it mixes what a command is with how it asks.
- **When it runs:** as today, an optional field's prompt has its Skip button, and the form is done when every field
  is answered or skipped. Not "once the required ones are there", which would drop an optional field the person had
  not reached yet.
- **An answered field** turns into `Field: value [Change]`. Change asks the field again in a new message at the
  bottom, and the value message is deleted. In a group a text field's prompt carries a `ForceReply`, which Telegram
  never lets the bot edit: that prompt is deleted and the value is sent as a new message.
- **Fields do not depend on each other.** A form renders every field before any is answered, so a field whose options
  depend on another answer (a city after a country) goes outside the record, after it. Re-rendering a dependent
  field when its source changes can come later without breaking anything.
- **No screen renderers in a form.** A field with a `ScreenParameterRenderer` fails startup: two of them would take
  turns on the one card. The one-card form (#158) may lift this.

## Approaches

Opt-in:

- **`@Form` on a parameter record, picked.** The form is exactly the record's fields; the method's other parameters
  are asked one at a time, so one method may mix both. It works wherever a parameter record works (`@BotCommand`,
  `@OnCommand`, `@OnCallback`), and mirrors `@CallbackAction`, which also marks a record type.
- **`@Form` on the method.** The form would be every missing parameter, with no mixing, and how a parameter is asked
  would be declared on the method rather than with the parameter.
- **`form = true` on `@BotCommand` / `@OnCommand`.** Rejected by the owner.

Build:

- **Inside the dispatcher, picked** (proposed by Claude, not contested). A form step sends the open fields' prompts
  through their usual renderers, turns answered ones into values, replaces rejected ones. Renderers stay unchanged.
- **A public `FormRenderer` bean** that gets all missing fields and lays them out. It would make #158 a second
  implementation, but it is public API designed before its second user exists, and the hard part (which message
  shows which field, closing, asking again) stays in the framework anyway.

## Behaviour

### Declaring

```java
@Form
public record NewTask(
    String title,
    @Parameter(rendering = @Rendering(optionsProvider = Members.class, onlyOptions = true)) String assignee,
    @Parameter(required = false) LocalDate due) {}

@OnCommand(value = "task", description = "New task")
public Mono<Screen> create(NewTask task) { ... }
```

- `@Form`: package `io.github.baevkir.sessionbot.annotation`, `@Target(TYPE)`, `@Retention(RUNTIME)`, no attributes.
  A record type carrying it is a form wherever a method takes it as a parameter record.
- Startup fails, with the parameter records' own checks (`RecordChecks`), on `@Form` on a `@CallbackAction` record
  and on a `@Form` type taken with `@Parameter` (one JSON answer, not a parameter record).
- Startup also fails on a form field whose renderer is a `ScreenParameterRenderer`: by `@Rendering(type)` always
  (beside `RendererChecks`), by `@Rendering(name)` where the starter resolves beans (the bean's type, read without
  creating it). A screen renderer found only when the field is asked fails the command.
- Without `@Form` nothing changes.

### When the form opens

- A step asks, as today, the first missing parameter in template order. When that parameter is a field of a `@Form`
  record, the step shows the form instead: a prompt for each of the record's fields with no answer and no message
  showing it, in template order, each through the field's own renderer, with its options and its `param.missing`
  text, as it would be asked alone.
- A field already answered when the form opens (by the command, `/task Buy milk`, or by a button) is not shown.
- Parameters outside the record are asked one at a time, as today, before or after the form by template order; one
  whose placeholder sits between the form's fields is asked after the form. Two `@Form` records in one method are two
  forms, one after the other.
- Every field is rendered before any is answered, and an open prompt is not rendered again when another field's
  answer changes: an `OptionsProvider` or a renderer reading another field of the same form sees it unanswered. The
  README says to put such a field outside the record, after it.

### Answering

- A tap on a field's prompt, or a reply to it, answers that field (placed as #139 places answers). The buttons carry
  nothing extra.
- A typed message that replies to nothing goes to the first open field, in template order, whose prompt has no
  buttons (a text field); with none, to the first open field. This only happens in a private chat: in a group the bot
  sees only replies to its own messages.
- The answered field's message shows its value: `form.value` (`{0}: {1}`, the field's display name and the value)
  with a Change button (`form.change`). In a private chat the prompt is edited into it. A prompt Telegram does not let
  the bot edit, a group's `ForceReply` prompt, is deleted and the value is sent as a new message. The person's own
  message stays until the end, as today.
- The value shown: the label of the matching option, as on its button, when the field has options; Yes or No
  (`button.yes`, `button.no`) for a `Boolean`; otherwise the answer as given (`2026-12-16`, `09:00`, the typed
  text), HTML-escaped. A skipped field shows `form.skipped` (`—`).
- A reply to a value message changes that field's answer, and its message shows the new value.
- An optional field's Skip skips that field only. Today `skip:N` lets the step skip every optional parameter up to N;
  in a form only N.
- A tap that turns the calendar's page or picks an hour renders that field's prompt only, editing it as today.
- **Change** (callback `#at:<position>`, no answers): the field's answer is cleared, its prompt is sent anew at the
  bottom, and the value message is deleted. The field is open again, so the form waits for it.
- **A rejected answer** (outside `onlyOptions`, or one that does not convert) is asked again for that field alone,
  with `param.notAnOption` or `param.invalid`, in a new prompt at the bottom. The field's previous message is deleted.
- One message shows a field at a time: whenever a field's prompt is sent anew, the message that showed it before is
  deleted.

### Running

- Once every field is answered or skipped, the step goes on as today: the next missing parameter outside the record,
  else the command runs. Every message of the conversation (prompts, values, the person's answers) is deleted when it
  ends, as today; in a group its prompts are deleted however it ends.
- After a `refreshContext` the form is shown anew, as a single prompt is today; the earlier messages go at the end.

### Groups and private conversations

- Prompts are shaped as today: in a group a prompt without buttons gets a selective `ForceReply` and replies to the
  member's latest public message, each field's prompt alike. A tap on another member's form gets
  `conversation.notYours`.
- Telegram lets a bot send about 20 messages a minute to one group, and a form sends a message per field at once: the
  README advises keeping a form in a group short.
- A private conversation in a group delivers each prompt through `EphemeralSends`, as today, and edits a value
  through the prompt's `MessageRef`. Whether Telegram takes several private replies to one tap is checked on the
  test bot before it is relied on.

## Goals, non-goals, anti-goals

- **Goals:** one round trip shows every missing field; answers in any order; changeable until the command runs;
  works in private chats, groups and private conversations; renderers, built-in and the app's, unchanged.
- **Non-goals:** the one-card layout (#158); showing pre-filled fields as values; a Done button; a form without a
  record; a public form renderer; a cap on the number of fields; fields that depend on each other; screen renderers
  in a form.
- **Anti-goals:** a command without `@Form` behaving differently; a renderer needing a change to work in a form; an
  answer landing silently in another field than the one it was given for.

## Constraints

- A public library: opt-in, backward compatible. New labels in the en, uk and ru bundles: `form.value`,
  `form.change`, `form.skipped`. The build fails on any compiler warning; only current telegrambots API.
- Callback data is capped at 64 bytes: Change carries `#at:<position>` only.
- Telegram never lets a bot edit a message sent with a `ForceReply`.

## Left to the builder

- How the conversation remembers, per field, the message showing it and whether it shows the prompt or the value
  (`ConversationState`'s prompts already pair a message with the `AskedParameter` it asks).
- Where the form step lives (`CommandsDispatcher`, or an internal class beside it), and how each prompt is recorded
  for its own field: the update handler records each message of a step as it executes it, under the parameter the
  step asks, so setting that parameter before each field's prompt in the step's stream is one way.
- The typed-text rule in both `CommandsDispatcher.target` and `ConversationState.pendingPosition`, which mirror each
  other.
- Docs: a "Forms" section in the README after "Parameter records", the CHANGELOG (0.10.0, Added), CLAUDE.md.

## Calls made by Claude, for the owner to check

- Change clears the field's answer, so the form waits for it again.
- Fields the command already answered are not shown.
- A typed message without a reply goes to the first open field without buttons, else the first open field.
- A rejected answer is asked again in a new prompt at the bottom, the field's old message deleted.
- The value shown: the option's label, Yes or No for a `Boolean`, else the answer as given; `—` when skipped.
- `@Form` misuse fails startup.
- Skip in a form skips its own field only.
- A parameter outside the record whose placeholder sits between the form's fields is asked after the form.
- After a `refreshContext` the form is shown anew; the earlier messages are deleted at the end.
