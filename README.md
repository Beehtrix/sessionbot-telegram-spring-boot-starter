# sessionbot-telegram-spring-boot-starter

[![CI](https://github.com/baevkir/sessionbot-telegram-spring-boot-starter/actions/workflows/ci.yml/badge.svg)](https://github.com/baevkir/sessionbot-telegram-spring-boot-starter/actions/workflows/ci.yml)
[![JitPack](https://jitpack.io/v/baevkir/sessionbot-telegram-spring-boot-starter.svg)](https://jitpack.io/#baevkir/sessionbot-telegram-spring-boot-starter)

A Spring Boot auto-configuration starter for building Telegram bots whose commands behave like
multi-step conversations. A command can ask the caller for missing arguments one at a time, over
inline keyboards or plain text replies, and the framework folds the accumulated answers into a
per-chat session until the command has everything it needs to run.

## Requirements

- Java 25
- Spring Boot 4.2 (4.1 works too)

The Telegram client (`org.telegram:telegrambots-*` 10) comes with the starter; you do not declare it.

## Installation

Releases are published on [JitPack](https://jitpack.io/#baevkir/sessionbot-telegram-spring-boot-starter).
The version is the git tag, `v` included.

**Maven** — add the JitPack repository and the dependency:

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>com.github.baevkir</groupId>
        <artifactId>sessionbot-telegram-spring-boot-starter</artifactId>
        <version>v0.10.0</version>
    </dependency>
</dependencies>
```

**Gradle:**

```kotlin
repositories {
    mavenCentral()
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.baevkir:sessionbot-telegram-spring-boot-starter:v0.10.0")
}
```

**A local build of `master`** — to try unreleased changes, install the snapshot into your local
Maven repository and depend on the project's own coordinates (no JitPack repository needed):

```bash
git clone https://github.com/baevkir/sessionbot-telegram-spring-boot-starter.git
cd sessionbot-telegram-spring-boot-starter
mvn install -DskipTests      # needs JDK 25
```

```xml
<dependency>
    <groupId>io.github.baevkir</groupId>
    <artifactId>sessionbot-telegram-spring-boot-starter</artifactId>
    <version>0.11.0-SNAPSHOT</version>
</dependency>
```

A snapshot only exists on the machine that installed it, so CI and Docker builds should use a
JitPack release.

Java packages live under `io.github.baevkir.sessionbot`; everything under
`io.github.baevkir.sessionbot.internal` is implementation detail with no compatibility guarantee.
Upgrading from the pre-release `com.kb:telegram-session-bot`? See the migration notes in
[CHANGELOG.md](CHANGELOG.md).

## Quick start

Set the two properties that activate the auto-configuration:

```yaml
sessionbot:
  telegram:
    token: ${BOT_TOKEN}
    bot-username: ${BOT_USERNAME}
```

Declare a command as a method on any bean, annotated `@OnCommand`:

```java
@Component
public class PingCommands {

    @OnCommand(value = "ping", description = "Replies with pong")
    public SendMessage ping(String chatId) {
        return SendMessage.builder().chatId(chatId).text("pong").build();
    }
}
```

The bot now answers `/ping` with "pong".

## Commands

A command is a method on any bean, annotated `@OnCommand`:

```java
@Component
@Guarded(FamilyOnly.class)                     // on the class, as for @OnCallback
public class TrainingCommands {

    @OnCommand(value = "today", description = "Today's training")
    public Mono<Screen> today(User from) { ... }

    @OnCommand(value = "train", description = "Start a training")    // /train asks for the plan
    public Mono<Response> train(@Parameter("planCode") String planCode, User from) { ... }

    @OnCommand(value = "start", description = "Join the bot")
    public Mono<Response> start(User from) { ... }

    @OnCommand("start")                        // /start CODE, from a deep link
    public Mono<Response> start(@Parameter("code") String code, User from) { ... }
}
```

`@OnCommand` takes the name, a `description` for `/help` and the menus, `hidden` to leave the command out of both,
and `ephemeral` (see [Private commands and screens](#private-commands-and-screens)). The `AuthInterceptor`,
`permit-commands`, guards on the class, renderers, options, return values and injected parameters all apply to it.
It is called through the bean, so the bean's proxies apply.

### One command, several methods

The methods of one bean that share a name are one command. Each method has a template, matched against the answers
the command has: its `arguments`, literals and `{placeholder}`s joined by `&`, else one placeholder per
`@Parameter`. A literal picks its method, so a command can branch:

```java
@Component
public class OrderCommands {

    @OnCommand(value = "order", description = "Orders")      // /order
    public Mono<Screen> menu() { ... }

    @OnCommand(value = "order", arguments = "buy&{product}")  // /order?buy&milk; /order buy asks for the product
    public Mono<Screen> buy(@Parameter("product") String product) { ... }

    @OnCommand(value = "order", arguments = "deliver&{street}&{note}")
    public Mono<Screen> deliver(Delivery delivery) { ... }    // a parameter record: its components are placeholders
}
```

A template names every `@Parameter` and every component of a [parameter record](#parameter-records). The template
that matches best wins: each literal counts 10, each placeholder −1. A placeholder with no `@Parameter` is a slot
the method reads from `getAnswers()` itself.

The methods without `arguments` are told apart by their number of `@Parameter`s. With no answers, the method
without `@Parameter`s runs, or else the one with the fewest, which asks for them; with n answers, of the methods
with at least n `@Parameter`s the one with the fewest. So the bot asks only for the parameters of the method it
picked: `/start` runs `start(from)`, `/start CODE` runs `start(code, from)` at once, and a method with more
`@Parameter`s than another is reached only by a button carrying more answers (`/x?a&b`). The method is picked again
on each update: a rejected answer is asked again with those after it dropped, so with `x(a)` and `x(a, b)` a button
`/x?BAD&v` ends in `x(a)`. A literal in a template, or an action (below), serves a flow like that better.

### When no template matches

Answers no template matches are dropped, and the command runs as `/name` would: `/today kitchen` runs `today`, and
a button left in a chat from before the templates changed runs or asks afresh, never with a value meant for an older
method. A command with no method for no answers, its templates all starting with a literal, then asks for the
answers: "Options … are not supported for command …". The answer a person gives next is kept, so a branch typed
after a wrong one is taken.

Text typed after a command is one answer: `/order buy milk` is the answer `buy milk`, which matches no literal. Like
a button that puts an unknown value where a template has a literal, it goes to a method without `arguments` whose
placeholder takes it, if the command has one. Type `/order buy`, then the product, or use a button.

A `@CommandFallback` method takes those calls instead, with the answers as they came:

```java
@CommandFallback("admin")                      // e.g. an old /admin?member&5 button
public Mono<Screen> stale(User from, CommandContext context) {
    return roster(from);                       // context.getAnswers() holds what was sent
}
```

It names the `@OnCommand` it falls back for, which its bean declares. It takes what a command method takes, except
`@Parameter`s and parameter records, since it has no template to bind them. It runs as the command's other methods
do, after the guards, and the conversation ends with it. A command has at most one.

### The menu

The menu lists `/help`, then each bean's commands, the beans as Spring orders the beans it injects as a `List`.
Beans with an order come first, by that order: `@Order` or `@Priority` on the `@Bean` method or on the class,
`Ordered`, or the order attribute of the bean's definition. The rest, and ties, follow in the order the context
registered them, so an app's own beans come before the ones a starter auto-configures. A bean's commands keep the
order its methods are declared in. A `@BotCommand` class (deprecated, see [Migrating from
`@BotCommand`](#migrating-from-botcommand)) lists its own command first.

A starter places its commands with `@Order` on its bean. An app moves a bean it does not own by setting the order
attribute on its definition, in a `BeanFactoryPostProcessor`:

```java
@Bean
static BeanFactoryPostProcessor adminCommandsFirst() {
    return beanFactory -> beanFactory.getBeanDefinition("adminCommands")
        .setAttribute(AbstractBeanDefinition.ORDER_ATTRIBUTE, 0);
}
```

The default menu is sent once the context has started, so it lists them; so must a per-chat menu (see [Per-chat
menus](#per-chat-menus)).

When Telegram cannot be reached at startup, the context still starts: registration is retried in the background,
waiting 5 s and then doubling up to `sessionbot.telegram.registration-max-backoff` (5 m). A wrong token (401 or
404) still fails startup. The default menu is sent again once the bot registers.

A command in the menu (any command not `hidden`) needs a description of at most 256 characters and a name of 1 to
32 lowercase Latin letters, digits or underscores, since Telegram refuses the whole menu for one entry it does not
take. A `{key}` label is not measured: it is resolved in each language.

### Startup checks

These fail startup, naming the method (`TrainingCommands.train (@OnCommand /train)`):

- a name that is empty or holds whitespace or one of `/@?&#:%`, or, unless `hidden`, is not 1 to 32 lowercase
  Latin letters, digits or underscores, as Telegram's menu requires;
- a name taken by `/help`, a `@BotCommand` or another bean's `@OnCommand`, or used as an action key;
- a `@Parameter` or record component without a placeholder of its name in the template; two methods with the same
  template; two methods that match the same answers equally (`{a}&{b}` and `{c}&{d}`, or `x&{a}` and `{b}&y`,
  which both match `x&y`);
- two methods without `arguments` that take the same number of `@Parameter`s, or a method with two `@Parameter`s
  of one name;
- methods of one command that differ in `hidden` or `ephemeral`, or give two descriptions (give it on one method,
  or the same on each);
- a command in the menu without a description, or with one over 256 characters: give one, shorten it, or
  `hidden = true`;
- a method that is also a `@CommandMethod`, a `@CommandFallback` or an `@OnCallback`, or takes a `@CallbackAction`
  record;
- a `@CommandFallback` naming no `@OnCommand` of its bean, two for one command, one that also has another role, one
  that takes a `@Parameter` or a parameter record, or one without a name on a bean with `@OnCommand` methods.

### Migrating from `@BotCommand`

`@BotCommand` and `@CommandMethod` are deprecated and will be removed in 0.12.0. To move a command:

- make the class a bean, with `@Component`, which `@BotCommand` carried;
- turn each `@CommandMethod(arguments = "…")` into `@OnCommand(value = "name", arguments = "…")`;
- put the description on one method, and `hidden` and `ephemeral` on every method;
- keep `@Guarded` on the class;
- turn `@CommandFallback` into `@CommandFallback("name")`.

Before:

```java
@BotCommand(value = "order", description = "Orders")
public class OrderCommand {

    @CommandMethod(arguments = "buy&{product}")
    public Mono<Screen> buy(@Parameter("product") String product) { ... }

    @CommandFallback
    public Mono<Screen> stale(CommandContext context) { ... }
}
```

After:

```java
@Component
public class OrderCommands {

    @OnCommand(value = "order", description = "Orders", arguments = "buy&{product}")
    public Mono<Screen> buy(@Parameter("product") String product) { ... }

    @CommandFallback("order")
    public Mono<Screen> stale(CommandContext context) { ... }
}
```

The templates stay the same, so buttons already in chats keep working, and the command keeps its place in the
menu.

## Parameters

A command method can require one or more answers, each a `@Parameter` bound to the `{placeholder}` of its name in
the method's template:

```java
@OnCommand(value = "order", description = "Order a product", arguments = "buy&{product}")
public Mono<SendMessage> buy(@Parameter("product") String product) {
    return Mono.just(SendMessage.builder().chatId("...").text("buying " + product).build());
}
```

When an answer is missing, the matching `ParameterRenderer` prompts for it (plain text, a date
picker, a yes/no keyboard, ...) and the command suspends until the reply arrives. The in-progress
state lives in a per-chat `CommandContext`, held in memory only: it does **not** survive a JVM
restart, and an idle chat's context is evicted after `sessionbot.telegram.chat-idle-ttl`. A bot that
needs durable multi-step state keeps it in its own storage.

An optional parameter (`@Parameter(required = false)`) is asked with a Skip button. Once skipped it is `null`, on
that step and every later one, and it is not asked again.

Inline-keyboard buttons carry their target command as a wire-format string built with
`CommandBuilder`:

```java
InlineKeyboardButton.builder()
    .text("Buy milk")
    .callbackData(CommandBuilder.create().command("order").addAnswer("buy").addAnswer("milk").build())
    .build();
```

Telegram caps callback data at 64 bytes; `CommandBuilder.build()` only logs a warning when the
result exceeds that limit, so keep command and answer strings short. The builder escapes the
characters the format reserves — `% ? & #` in answers, and additionally `:` in dynamic parameters
(where it splits key from value) — so an answer or parameter value round-trips through those
characters. Two exceptions: an answer-only button (no `command(...)`) whose first answer starts with
`/` is read back as a command, not as answers, since a leading `/` is not itself escaped; and trailing
empty answers are dropped on the way back in, since they are joined and split with the same `&`
separator.

Besides answers, a button can carry control parameters after `#`: `#skip:<index>` (`skipAnswer(index)`), the skip
button of an optional parameter, and `#at:<position>` (`at(position)`), the template position its answers start
at (see [Answers by position](#answers-by-position)).

Every button tap is answered, which stops the spinner Telegram shows on the button: once the tap has been
handled, or after `sessionbot.telegram.callback-answer-timeout` (3 s) if that takes longer. To show a toast
or an alert, a command returns its own `AnswerCallbackQuery` for the tap that ran it before that timeout;
the tap is then not answered again. That tap is the latest update, which after a prompt is not the one that
opened the command:

```java
var tap = context.getCurrentUpdate().orElse(context.getCommandUpdate());
return AnswerCallbackQuery.builder().callbackQueryId(tap.getUpdate().getCallbackQuery().getId()).text("Saved").build();
```

An answer that comes after the timeout is shown as a message instead, with its text and a close button.

- In a private chat it is a plain message.
- In any other chat only the tapper sees it. Telegram accepts this within about 15 seconds of the tap; after that,
  only if the bot is an admin of the chat. Otherwise the answer is dropped with a warning.

A toast's message deletes itself after `sessionbot.telegram.late-answer-ttl` (1 minute); an alert's stays until it
is closed. An answer with a `url` is still dropped, and so is one to a tap on an inline message, which has no chat.
`late-answer-ttl: 0` drops every late answer, as before 0.11.0.

Only button presses are read as wire format. Text the user types while a command waits for input is
taken as one answer, verbatim — `Tom & Jerry` stays a single value — and a typed command such as
`/order?buy` may carry answers but never the control parameters (`#...`) a button can.

### Choices

A parameter can offer options as buttons: listed on the annotation, taken from its enum type, or computed for
this conversation by an `OptionsProvider` bean:

```java
@OnCommand(value = "pick", description = "Pick", arguments = "size&{size}")
public SendMessage size(@Parameter(value = "size", rendering = @Rendering(options = {
        @RenderingOption(value = "s", displayValue = "Small"),
        @RenderingOption(value = "m", displayValue = "Medium")}, onlyOptions = true)) String size) { ... }

@OnCommand(value = "pick", arguments = "color&{color}")
public SendMessage color(@Parameter("color") Color color) { ... }           // an enum offers its constants

@OnCommand(value = "pick", arguments = "plan&{plan}")
public SendMessage plan(@Parameter(value = "plan",
        rendering = @Rendering(optionsProvider = PlanOptions.class, onlyOptions = true)) String plan) { ... }

@Component
class PlanOptions implements OptionsProvider {
    public Publisher<ParameterOption> options(CommandContext context) {
        return plans.of(context.getUser().getId()).map(plan -> new ParameterOption(plan.code(), plan.name()));
    }
}
```

An option's value is what its button sends back, so keep it short (callback data is capped at 64
bytes); its label may be a `{key}` from your messages. An enum constant's value is what Jackson writes for
it (its name, unless `@JsonProperty` or `@JsonValue` says otherwise) and its label its `toString()`. The
buttons wrap three to a row.

Options are suggestions: the person may still type something else. With `onlyOptions = true` any other
answer — typed, tapped or carried by the command itself — is dropped and the parameter asked again,
saying to choose one of the options. An enum parameter accepts any answer that converts to one of its
constants and asks again otherwise.

A provider is called when the parameter is asked for and, with `onlyOptions`, on every later step of the
conversation, so keep it cheap; if its options change, an answer no longer among them is asked again. A
provider that returns no options leaves an `onlyOptions` parameter unanswerable with the default renderer:
return at least one, or give the parameter a renderer of its own, which receives the empty list and can
say why. Setting both `options` and `optionsProvider`, `onlyOptions` with no options, or a provider type
with no bean fails startup. A rejected answer is dropped alone: the answers after it stay, literals included.

Any other answer that does not convert to its parameter's type (`abc` for a `Long`, a date that does not
parse) is asked again too, saying to enter a valid value (label `param.invalid`). The same renderer prompts
again, so a date picker or a yes/no keyboard is shown anew. A button whose value does not convert is the bot's
own mistake, so it is also logged as a warning.

### Dates and times

A `LocalDate` parameter is asked with a calendar, a `LocalTime` one with an hour grid and then that hour's quarter
hours. A row of quick answers above each takes one tap:

```
Due date? (Format: 2026-12-13)      What time?
[Today][Tomorrow][In 2 days]        [Now][09:00][12:00][18:00]
[     December 2026     ]           [00][01][02][03][04][05]
 …                                   …
```

The labels are in the viewer's language (`date.today`, `date.tomorrow`, `date.dayAfterTomorrow`, `time.now`); the
minute step has no quick row. A parameter's own options take the place of these buttons, three to a row, and show
even with `sessionbot.telegram.quick-answers=false`, which turns off only the defaults:

```java
@OnCommand(value = "alarm", description = "Alarms", arguments = "remind&{at}")
public SendMessage remind(@Parameter(value = "at", rendering = @Rendering(options = {
        @RenderingOption("08:30"), @RenderingOption("20:30")})) LocalTime at) { ... }
```

An `OptionsProvider` gives a relative answer, such as in an hour.

Today, Now, the calendar's first month, its today marker and the hint's example date are read in
`sessionbot.telegram.time-zone`, the JVM's zone by default; Telegram does not tell a user's zone, so it is one per
bot. A button's value is fixed when the prompt is drawn: Now is the time it was shown, and Today tapped after
midnight still answers the day before.

Both settings reach the starter's own renderers only. A `DateParameterRenderer` or `TimeParameterRenderer` an app
builds itself takes a `Clock` and the switch in its constructor; `new DateParameterRenderer(labels)` keeps the JVM's
zone and the quick answers.

### Parameter records

A record can group a method's answers, with each one's `@Parameter` on its component instead of in a long
signature:

```java
public record NewTask(
    String title,                                             // a required answer named "title"
    @Parameter(displayName = "{task.assignee:Assignee}",
        rendering = @Rendering(optionsProvider = Members.class, onlyOptions = true)) String assignee,
    @Parameter(required = false) LocalDate due) {}            // asked, with a skip button

@Component
public class TaskCommands {

    @OnCommand(value = "task", description = "New task")
    public Mono<Screen> create(NewTask task, User from) { ... }

    @OnCallback                                               // asked after the action's components
    public Mono<Response> copy(CopyTask action, NewTask task) { ... }
}

@Component
public class OrderCommands {

    public record Purchase(String product, @Parameter(required = false) Long count) {}

    @OnCommand(value = "order", description = "Order a product",
               arguments = "buy&{product}&{count}")          // components bind by name
    public Mono<SendMessage> buy(Purchase purchase) { ... }
}
```

A parameter is such a record when its type is a record that is not a `@CallbackAction` and the parameter has no
`@Parameter`; with one, the record stays a single answer, converted as before. A component without `@Parameter` is
a required answer named and shown after the component, with the default renderer. The components take the
record's place among the method's `@Parameter`s, in their declared order: a template binds each to its
`{placeholder}` by name, and an `@OnCommand` without `arguments` and an `@OnCallback` ask them in that order, each
counting as one `@Parameter`. Each is asked, checked against its options and asked again on its own, as a `@Parameter` is; a
skipped optional component is `null`.

The record is built through its canonical constructor once every component has its answer, so a compact
constructor can check them together. An exception it throws is the command's error, passed to the
`ErrorHandler`s as a `BotCommandException`; nothing is asked again.

The answers of an `@OnCommand` without `arguments` or of an `@OnCallback` travel in the order of its `@Parameter`s
and record components, so reordering them, or a record's components, changes which answer a button already in a chat fills.

Besides the template, options and `@OnCommand` checks, which apply to each component as to a `@Parameter`, these
fail startup, naming the command and the method: a component and another answer of one name; an optional
component of a primitive type (make it an `Integer`, …); a generic record; a component of an injected type
(`User`, `Update`, `UpdateWrapper`, `DynamicParameters`, `CommandContext`), which belongs on the method; and a
`@CommandFallback` taking a record.

Records do not nest: a component that is itself a record is not expanded. Without `@Parameter` it fails startup;
take that record as a parameter of the method instead. With `@Parameter` it is one answer, converted from its text
like any other, so its type must convert from a string (a `String` `@JsonCreator`, say).

### Forms

`@Form` on a parameter record asks its missing components all at once, each in its own message, instead of one at
a time. The person answers them in any order and can change an answer until the command runs:

```java
@Form
public record NewTask(
    String title,
    @Parameter(rendering = @Rendering(optionsProvider = Members.class, onlyOptions = true)) String assignee,
    @Parameter(required = false) LocalDate due) {}

@OnCommand(value = "task", description = "New task")
public Mono<Screen> create(NewTask task) { ... }
```

```
/task
Please provide the field 'Title'.                                     ← a text field, no buttons
Please provide the field 'Assignee'.  [Mom][Dad][All]
Please provide the field 'Due'. (Format: 2026-12-16)  [Today][Tomorrow][In 2 days] … [Skip]
```

After a tap on Dad and "Buy milk" typed without a reply:

```
Title: Buy milk  [Change]
Assignee: Dad    [Change]
Please provide the field 'Due'. (Format: 2026-12-16)  [Today][Tomorrow][In 2 days] … [Skip]
```

- Each field is asked through its own renderer, with its options, as it would be asked alone. A field already
  answered when the form opens, by the command's text or a button, is not shown.
- A tap on a field's buttons, or a reply to its prompt, answers that field. Text typed without a reply goes to the
  first open field without buttons, else to the first open field.
- An answered field's message shows `Field: value` (label `form.value`) with a Change button (`form.change`). The
  value is the matching option's label when the field has options, Yes or No for a `Boolean`, else the answer as
  given; a skipped field shows `—` (`form.skipped`). A reply to that message changes the answer. Change asks the
  field again in a new message at the bottom and deletes the value.
- An optional field's Skip skips that field only. An answer outside the options, or one that does not convert, is
  asked again for that field alone, in a new message at the bottom.
- Once every field is answered or skipped, the conversation goes on: the next parameter outside the record, else the
  command runs, and the conversation's messages are deleted as usual. After a `refreshContext` the form is shown
  anew.

The method's other parameters are asked one at a time, before or after the form by their place in the template; one
whose placeholder sits between the form's fields is asked after the form. Two `@Form` records in one method are two
forms, one after the other.

Every field is rendered before any is answered, so an `OptionsProvider` or renderer that reads another field of the
same form sees it unanswered: put a field whose options depend on another one (a city after its country) outside the
record, after it.

Startup fails on `@Form` on a type that is no record, on a `@CallbackAction` record, and on a `@Form` record taken
with `@Parameter`, which makes it one answer. It also fails on a field whose renderer is a `ScreenParameterRenderer`,
named by `@Rendering(type)`, or by name where the starter looks beans up; one found only when the field is asked
fails the command.

In a group, a text field's prompt is a selective `ForceReply`, which Telegram does not let the bot edit: its value is
sent as a new message and the prompt deleted. A tap on another member's form is refused, as on any prompt of theirs.
Telegram lets a bot send about 20 messages a minute to one group, and a form sends one per field at once, so keep a
group's forms short. A private conversation in a group asks every field privately; opened by a tap, it sends each
prompt as a reply to that tap, which Telegram allows for several messages, so it needs no admin rights.

### Answers by position

Each answer has a position: its place in the method's template, which for an `@OnCommand` without `arguments` and
an `@OnCallback` is the order of their `@Parameter`s (after an action's components). A prompt remembers the parameter it asks, so its answer goes
to that position however far the conversation has gone:

- A tap on an older prompt's button, or a reply to it, changes that answer and keeps the others; the question the
  command waits on is then sent again. Text typed without a reply answers the latest question (in a form, its
  first open text field).
- A button names a position itself with `CommandBuilder.at(position)`: its answers fill that position and the
  ones after it. Without answers, it asks that position again, which makes an "Edit" button:

  ```java
  CommandBuilder.create().at(1).addAnswer("p2").build()   // answers the second position with "p2"
  CommandBuilder.create().at(1).build()                   // asks the second position again
  ```

- An answer outside its options, or one that does not convert, is asked again on its own; the answers after it
  stay.
- Changing a literal of the template picks the method of the new one. With `book&{plan}&{qty}` and `plan&{plan}`,
  turning `book` into `plan` keeps the `plan` answer, since the new method has a placeholder of that name, and
  drops `qty`; a prompt of the old branch then answers nothing.
- `getAnswers()` holds `null` at a position not answered yet, as when a later position is answered first; there is
  none after the last answer.

A position past every template of the command, or a tap on a prompt whose parameter the current method no longer
has, is ignored. An `@OnCallback` action's components always start at position 0, so a tap on its button that
carries a position is out of date.

### Prompts as screens

A renderer can prompt with a screen instead of Telegram methods: implement `ScreenParameterRenderer`, whose
`render` returns a `Response`, and name it with `@Rendering(name = ...)` or `@Rendering(type = ...)` as any renderer.
The request's text is HTML, so show it with `Text.trusted`:

```java
@Component("dueRenderer")
public class DueRenderer implements ScreenParameterRenderer {

    @Override
    public Mono<Response> render(ParameterRequest request) {
        var today = LocalDate.now();
        return Mono.just(Response.onCard(Screen.of(Text.trusted(request.getText()))
            .row(Button.data("Today", CommandBuilder.create().addAnswer(today.toString()).build()),
                 Button.data("Tomorrow", CommandBuilder.create().addAnswer(today.plusDays(1).toString()).build()))));
    }
}

@OnCommand(value = "task", description = "Tasks", arguments = "due&{task}&{due}")
public Mono<Response> due(@Parameter("task") Long task,
                          @Parameter(value = "due", rendering = @Rendering(name = "dueRenderer")) LocalDate due) {
    return tasks.setDue(task, due).map(saved -> Response.onCard(cards.task(saved)));
}
```

Tapped on a task card, `[Due date]` turns that card into the calendar, and the day tapped there shows the task on
the same card again.

- The response runs as a command's does: its screens are rendered before anything is sent, a toast answers the tap,
  and every step is allowed. A rejected answer is asked again through the same renderer, the hint in the request's
  text.
- Every message a step shows is a prompt of the parameter: a tap on it or a reply to it answers it. A message the
  response sends is deleted when the conversation ends, as any prompt is. A message it edits, the card above all,
  stays in the chat, unless the conversation sent it as a prompt, as a calendar paged in place.
- The conversation's card is the message it was opened from by a tap. When a prompt's `onCard` has to send a message
  instead (the command was typed, or the card is gone or cannot show the screen), that message becomes the card: the
  later prompts, the command's own `Response.onCard` and `deleteCard`, and `ScreenSender.onCard` with the
  conversation's context show on it, and it stays in the chat. `CommandContext.getOpeningCallbackMessage()` is still
  the message the conversation was opened from. Two new messages never become the card and are deleted at the end:
  a text prompt without buttons sent with a `ForceReply` (below), which Telegram lets no one edit, and the member's
  private copy that `onCardEphemeral` shows in a public conversation that has a card, so the shared card stays the
  card.
- In a group, a text prompt sent as a new message gets a `ForceReply` when it has no buttons and replies to the
  member's latest message, as any prompt does; in a private conversation it goes to the member only.
- `@Rendering(type = ...)` names a `ParameterRenderer` or a `ScreenParameterRenderer`; another type fails startup.
  The default renderer and the built-in ones stay `ParameterRenderer`s, and so must an app's own
  `defaultParameterRenderer` bean: a parameter that wants a screen names its renderer.

### The conversation: `CommandContext`

A command method, guard, handler or renderer can take a `CommandContext` — a read-only view of the
chat's conversation: `getChatId()`, `getUser()`, `getCommand()`, `getAnswers()`,
`getCommandUpdate()` (the command, or the bare update itself outside a command),
`getCurrentUpdate()`, `getCallbackMessage()` (the message whose button was tapped),
`getOpeningCallbackMessage()` (the message whose button opened the command), their ids
`getCallbackMessageId()` and `getOpeningCallbackMessageId()`, and `getDynamicParams()`. Only the library
advances the conversation. In tests, build one with `CommandContext.of(update)`.

To edit the card a command was started from, use `getOpeningCallbackMessage()`: after a tap on a
parameter prompt `getCallbackMessage()` is the prompt, which the library deletes once the command has run.

### Arguments of your own types

A method can take a value of the app's own type, such as the caller's account: mark the parameter `@Resolved`, and
an `ArgumentResolver` bean of that type gives it.

```java
@Component
class CallerArgument implements ArgumentResolver<Caller> {
    public Mono<Caller> resolve(CommandContext context) {
        return callers.current(context.getUser().getId());
    }
}

@OnCallback
public Mono<Screen> open(OpenSettings action, @Resolved Caller caller) {
    return lists.viewFor(caller, action.listId()).flatMap(list -> presenter.settings(caller, list));
}
```

A resolver gives exactly its type: a `Caller` resolver gives no `Principal` parameter, nor the reverse. The value is
resolved when the method runs, once however many parameters take it, and never on a step that asks for an answer.
An empty result fails the update, unless the parameter is an `Optional<Caller>`, which is then empty; a resolver's
error fails it as the method's own would. `@OnCommand`, `@CommandFallback` and `@OnCallback` methods take
`@Resolved` parameters; a bare handler, an options provider or a renderer injects the resolver bean and calls it.

Startup fails on two resolvers of one type, a resolver whose type cannot be read (a raw `ArgumentResolver`) or that
gives a type the library injects, `@Resolved` on a `@Parameter`, an injected type, a raw `Optional` or a record's
component, a generic type on either side (resolvers are matched by class: wrap a `List<Role>` in a record of your
own), and, with a token, on a `@Resolved` type no resolver gives.

## Buttons with typed actions

A button can carry a typed action instead of a hand-built command string: a record annotated
`@CallbackAction`, handled by an `@OnCallback` method on any bean, so the compiler checks that a button
and its handler agree.

```java
@CallbackAction("sb")                          // the key: a hidden command name
public record OpenBoard(long listId) {}

@Component
public class BoardActions {                    // any bean; @Guarded on the class applies

    @OnCallback
    public Mono<Screen> open(OpenBoard action, User from) {
        return boards.find(action.listId(), from).map(boardScreen::render);   // shown on the tapped card
    }

    @OnCallback                                // a @Parameter besides the action is asked for
    public Mono<Response> rename(RenameList action, @Parameter("name") String name) { ... }
}

Button.of("Open", new OpenBoard(42))           // in a Screen (see below); callback data "/sb?42"
CommandBuilder.action(new OpenBoard(42)).build()   // the same data, for a keyboard built by hand
```

An action travels as a hidden command: its key, then its components as answers in declaration order. A
tap folds, authorizes (`permit-commands` takes action keys too), runs the guards and asks for the
handler's `@Parameter`s, after the components, exactly as a tap on a command button does; actions are
absent from `/help` and the menus. A handler takes what an `@OnCommand` method can and returns what it may,
a `Screen` or a `Response` included.
Handlers are found once the singletons exist, so a proxied bean (`@Transactional`) is invoked through
its proxy, and the bot starts polling after they are registered.

- **Components** are `String`, `boolean`, `int`, `long`, `BigDecimal`, `UUID`, `LocalDate`, their boxes
  and enums, written with fixed rules (ISO dates, enum `name()`, plain decimals), not through your
  `ObjectMapper`. A component that is not a primitive may be `null`.
- **64 bytes.** Telegram caps callback data at 64 bytes; `Button.of` fails over it and `build()` warns, so
  keep keys and components short. For a free-text component, such as a name or a note,
  `CallbackActions.fit` builds the action with the longest start of the text that fits. It measures the
  text as it travels, escapes and UTF-8 included, and cuts between characters, so a flag or an emoji
  stays whole:

  ```java
  Button.of("Invite", CallbackActions.fit(name -> new InviteMember(userId, name), displayName))
  ```

  The handler gets the cut text, so look the whole one up by id where it matters. An action over 64
  bytes even without the text fails.
- **Startup checks.** A key that is empty, holds whitespace or one of `/ @ ? & # : %`, or equals `help`
  or another command's or action's key; a component of another type; two handlers for one record; a
  handler without exactly one action: each fails startup, naming the record and the method. Without a
  token they are checked too, but nothing is registered.
- **Stale buttons.** Buttons stay in chats after the record changes. A component appended at the end is
  `null` on older buttons, unless they also carry answers for the handler's `@Parameter`s: those would
  be read as the new component, so such buttons need a new key. A missing primitive component, a value that no longer decodes (a renamed enum
  constant) or a constructor rejecting the values makes a tap stale: it gets a toast ("This button is out
  of date", label `action.stale`) and no handler runs. Dropping or reordering components needs a new key.
- **Trust.** Callback data can be forged and a user can type `/sb 42`, as with any hidden command: a
  handler checks that the caller may act on the ids its action carries.

## Screens

A screen is what a message shows, built from its data as a plain value: `Text` (see
[Composing text](#composing-text)) and a keyboard. The same screen is sent, or edited in place.

```java
public Screen render(List<ShoppingListView> lists, Map<Long, Integer> pending) {
    return Screen.of(lists.isEmpty() ? t("lists.empty") : line("🛒 ", bold("Shopping lists")))
        .grid(1, lists, list -> Button.of(list.name() + " · " + pending.getOrDefault(list.id(), 0),
                                          new OpenBoard(list.id())))
        .row(Button.of("{button.newList:➕ New list}", new NewList()));
}
```

- **Keyboards.** `row(buttons...)`, `grid(perRow, buttons)`, `grid(perRow, items, mapper)` and
  `keyboard(Keyboard)`. A `Keyboard` has the same methods without text, so a pager or a back row is a
  method returning one. A `null` button is skipped and an empty row dropped, so a button shown only
  sometimes is `row(admin ? Button.of(...) : null)`.
- **Buttons.** `Button.of(label, action)` (a typed action; over 64 bytes it fails when built),
  `Button.data(label, callbackData)` (an existing command, built with `CommandBuilder`),
  `Button.url(label, url)`, `Button.close()` (the close button of
  [messages that delete themselves](#messages-that-delete-themselves)) and `Button.raw(button)` for
  any other kind. A label is resolved in the viewer's language, so `{code:fallback}` works.
- **Files.** `Screen.photo(media)`, `document`, `video`, `animation`, `audio` and `voice` take an optional
  caption, a `Text` as above; `videoNote(media)` and `sticker(media)` have none. `Media.id(fileId)` is a
  file Telegram already has, `Media.url(url)` one it fetches, and `Media.bytes(name, bytes)` an upload,
  read anew for every call, so a retried send uploads it again. `Screen.album(items...)` sends 2 to 10
  photos and videos, documents, or audio files together (see below).
- **Places and the rest.** `Screen.location(latitude, longitude)`, `liveLocation(latitude, longitude,
  period)` for 60 seconds to 24 hours, or `Duration.ofSeconds(Integer.MAX_VALUE)` for no end (an edit
  moves it and keeps the card's period), `venue(latitude, longitude, title, address)`,
  `contact(phoneNumber, firstName)`, `dice()` or `dice(emoji)`, and `poll(question, options)` of 2 to 12
  options, with `.anonymous(false)` for a poll that shows who voted. Telegram sends a dice or a poll to
  no single member, so a private send of one is dropped with a WARN, except in a private chat.
- **Checks.** Rendering fails with `IllegalArgumentException` when the text is empty or over Telegram's
  4096 visible characters, a caption is over 1024, an album is not one Telegram sends, a live period is
  outside 60 seconds to 24 hours, a poll has an empty question or option or not 2 to 12 options, or no
  `@OnCallback` method handles a button's action.
- **Silent.** `screen.silent()` is the same screen sent without a sound (Telegram's
  `disable_notification`), say for a notice at night: every send of it asks so, including one sent in
  place of a card that cannot be edited. An edit never notifies anyway.

An `@OnCommand` or `@OnCallback` method returns a `Screen`, meaning "show it on the card", or a
`Response`, or a `Mono`/`Flux` of either, mixed with the Telegram methods it may return as before; all
run in order.

```java
return Response.onCard(boardScreen.render(view)).toast("Saved");
return Response.deleteCard().then(Response.send(listsScreen.render(lists)));
```

- `Response.onCard(screen)` edits the card the conversation was opened from (the message whose button
  started it), else sends a new message. `send(screen)`, `edit(messageId, screen)` (else send),
  `deleteCard()`, `delete(messageIds)`, and `then(response)` to add another response's steps.
  `edit(ref, screen)` and `delete(refs...)` take a `MessageRef`, so they reach an ephemeral or
  inline-mode message too; an inline-mode message cannot be deleted, so it loses its keyboard instead.
- `.toast(text)` or `.alert(text)` answers the tap, before the steps. A conversation completed by a
  typed reply has no tap to answer, so the toast is dropped there. `Response.empty().toast(...)` only
  answers.
- Fallbacks: an edit that changes nothing succeeds; an edit of a card that is gone, or too old to edit,
  sends a new message; a message too old to delete (48 hours) loses its keyboard instead. A step
  Telegram still refuses is logged, and the next steps run.

A screen of any kind goes on a card of any kind. The screen picks the edit: text edits the text, a
photo, document, video, animation or audio screen the file, its caption and keyboard at once, so a text
card becomes a photo in place, and a live location moves the card's live location. When Telegram
refuses because the card is of another kind (a photo card shown text), or no edit makes the screen (a
sticker, a voice message, a video note, a static location, a venue, a contact, a dice, a poll), the card
is replaced: the screen is sent as a new message, then the card is deleted, or loses its keyboard where
Telegram keeps it. The keyboard goes first, which Telegram allows only on the bot's own messages, so a
wrong message id never deletes a member's message. A channel is the exception: a bot allowed to edit
other admins' posts can drop their keyboard too, so a wrong id there can delete one. A card Telegram
says "can't be edited", as it says of a sticker, a dice or a contact shown text, keeps its old message
next to the new one.

Two screens change a card without being a message of their own, so they only edit, and fail with the
card's `MessageUnavailableException` when it is gone instead of sending anything. Like any screen, each
holds the card's whole keyboard, so one without rows removes its buttons:

```java
var refresh = Button.of("Refresh", new Refresh());
return Response.onCard(Screen.caption(t("digest.stale")).row(refresh));   // same chart, new caption, no upload
return Response.onCard(Screen.unchanged().row(refresh));   // keyboard only
```

`ScreenSender` does the same from your own code, or when you need the message a screen ended up in:
`onCard(context, screen)` emits the card or the message sent in its place, and `send(chatId, screen,
viewer)` / `show(chatId, messageId, screen, viewer)` work outside a command (`viewer` picks the
language). `showOnCard(context, screen)` and `show(ref, screen, viewer)` do the same on a card of any
kind (a chat, business, ephemeral or inline-mode message) and emit the `MessageRef` of where the screen
ended up. A gone ephemeral card is sent anew to its receiver only; a gone inline-mode card fails, since
it has no chat to send to, and an inline-mode card takes no upload: `Media.bytes` on one fails before
any call, while `Media.id` and `Media.url` work. `edit(ref, screen, viewer)` and `edit(chatId,
messageId, screen, viewer)` only edit: they complete empty, an unchanged message too, and never send a
message in place of one that is gone or cannot be edited, but fail with its
`MessageUnavailableException`, say for a scheduler that updates copies of a notice where they still are;
a screen no edit makes, such as a sticker, fails before any call. It works without a token too, sending
nothing.

```java
return screens.onCard(context, boardScreen.render(view))
    .flatMap(card -> boards.remember(chatId, card.getMessageId(), caller, listId));
```

An album is several messages, so it is only sent, never shown on a card: `Response.send(album)`,
`ScreenSender.send(chatId, album, viewer)`, which emits the first message, and
`ScreenSender.sendAlbum(chatId, album, viewer)`, which emits them all, so you can keep their ids.
`onCard`, `edit`, `show` and `onCardEphemeral` fail with `IllegalArgumentException` for one. Each item is
a photo, video, document or audio screen with its own caption and no keyboard, and the album is silent
when it or any item is. Photos mix with videos, documents and audio only with their own kind, and each
`Media.bytes` upload needs its own name, since Telegram attaches files by name.

```java
// the digest's charts, each message's ref kept
return screens.sendAlbum(chatId, Screen.album(
        Screen.photo(Media.bytes("weight.png", weight), t("digest.weight")),
        Screen.photo(Media.bytes("steps.png", steps))), viewer)
    .flatMap(charts -> digests.remember(chatId, charts.stream().map(MessageRef::of).toList()));

// later, with a kept ref: one chart replaced in place, or only its caption changed
return screens.show(weightChart, Screen.photo(Media.bytes("weight.png", newWeight)), viewer);
return screens.show(weightChart, Screen.caption(t("digest.stale")), viewer);
```

An item shown a file of another type (a document on a photo) is replaced by a message of its own. Telegram
sends no album to one member only, so a private send of one is dropped with a WARN, except in a private
chat, where it is sent.

Screens and responses compare with `equals`, so a presenter is tested without Telegram:
`assertThat(screen.button("Open").flatMap(Button::action)).contains(new OpenBoard(42))`.

## Bare updates

An update that is not a command — plain text, a shared contact, an uploaded document, a photo — is routed to
a bean of the matching handler interface:

- `TextHandler` — plain text sent outside any command flow; the first bean whose `supports(String)`
  matches wins.
- `ContactHandler` — a shared contact; the first bean whose `supports(Contact)` matches wins.
- `DocumentHandler` — an uploaded document; the first bean whose `supports(Document)` matches wins.
- `PhotoHandler` — a photo; the first bean whose `supports(List<PhotoSize>)` matches wins. The list
  holds the sizes Telegram sent for that one photo; the caption and media group id are on
  `context.getCommandUpdate()` (`getCaption()`, `getMediaGroupId()`). An album arrives as one update
  per photo sharing a media group id.
- `ReplyHandler` — claims a plain text the bot was waiting for, such as the answer to a question it
  asked. The text is one sent outside any command flow (text typed while a command waits for an
  answer goes to the command) and arrives verbatim. `claim(CommandContext, String)` returns a
  `Mono<Reply>`: empty passes the text on, and `Reply.of(…)` or `Reply.silent()` takes it. What the
  bot is waiting for is kept by the bot, not by the library.
- `TextRouter` — picks the command a plain text means, once no `ReplyHandler` claimed it and no
  `TextHandler` supports it. `route(CommandContext, String, List<CommandOption>)` returns a
  `Mono<TextRoute>` naming a command id and an optional argument, and the command runs exactly as if
  the sender had typed `/command argument`: the argument is one verbatim answer, and the
  `AuthInterceptor`, the command's guards and its parameter prompts all apply. A route may name a
  hidden command. While the command waits for an answer, the sender's next message answers it.
  `options` are the visible commands the sender's guards permit, with their menu descriptions. Only
  the first `TextRouter` bean in order is asked, and the library sends a `typing` chat action before
  asking it. An empty result, an error (logged at WARN), or a command id the bot does not have shows
  `/help`. With a `TextRouter` bean, the `AuthInterceptor` runs on every bare text first, as with a
  `ReplyHandler`.

Dispatch tries contact, then document, then photo, then the `ReplyHandler` beans in order, then
text, then the `TextRouter`, and the first match handles the update.

A `TextHandler`, `ContactHandler`, `DocumentHandler` or `PhotoHandler` returns a `Publisher<?>` of Telegram
methods, `Screen`s or `Response`s, run as a command's are; a single screen is `Mono.just(screen)`. With no card
to edit, `onCard` sends a new message. Any other element is skipped.

```java
@Component
class Notes implements TextHandler {

    public boolean supports(String text) {
        return true;
    }

    public Mono<Response> handle(CommandContext context, String text) {
        return Mono.just(Response.send(Screen.of(Text.of("Saved: " + text))));
    }
}
```

To read the file a document or photo carries, inject `FileDownloader` and call
`download(fileId, maxBytes)`. It returns the bytes in memory, or fails with `FileTooLargeException` over
the cap, whether or not Telegram reports the size. Telegram answers `getFile` only after copying the file
to its Bot API server, which can take longer than the 10 seconds the message client waits, so downloads
run on a client of their own that waits `sessionbot.telegram.file-timeout` per attempt. A `getFile`
left unanswered is tried once more on a new connection.

With no handler registered, or none matching, the update falls through to the default `/help`
behavior.

**Known limitation:** if a bare-update handler (or the fallback `/help`) fails, the error reply is
sent and the chat's update stream ends there — any further updates already queued for that chat in
the same burst are dropped, not merely delayed. The chat resumes normally on its next incoming update.

## Every other update

An edit, a reaction, an inline query, a payment, a join request, a location or sticker sent outside a
command: anything the starter does not handle itself reaches the first `UpdateHandler` bean whose
`supports` matches.

```java
@Component
class Reactions implements UpdateHandler {

    public boolean supports(Update update) {
        return update.hasMessageReaction();
    }

    public Mono<SendMessage> handle(CommandContext context, Update update) {
        return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("Thanks!").build());
    }
}
```

- **In the chat's turn, outside its conversation.** An update that names a chat (an edit, a reaction, a
  membership change) waits its turn with the chat's other updates, but never becomes part of the conversation:
  an edit during `/add` is not read as the answer to its question. Inline queries, payments, a tap on an inline
  message, and every kind that names no chat run on their own, never behind a chat's dispatch.
  `context.getChatId()` is `null` for an update that names no chat.
- **Who may send it.** The `AuthInterceptor` admits the sender first. An update it refuses is dropped
  without a reply, unless it is a message (it then gets the unauthorized reply, as a document does). A
  handler of updates from strangers by nature (a join request, a new member, a first payment) overrides
  `requiresAuthorization(update)` to return `false`. An update with no sender (a channel post, an anonymous
  reaction, a boost, a reaction count) is not checked: its handler decides whom to serve, since anyone can add
  the bot to their own channel.
- **Taps on inline messages** are answered like every tap, unless the handler returns its own
  `AnswerCallbackQuery` or a `Response.toast`. Commands and typed actions do not run there: an inline message has no chat for a
  conversation.
- **What nobody handles** is dropped on arrival, so it costs nothing. A message with no text and no handler
  still gets `/help`.

`BotMembershipHandler` learns about the bot's own membership: a user `BLOCKED` or `UNBLOCKED` it, or it
was `ADDED` to or `REMOVED` from a group or channel (`OTHER` for a promotion or a restriction). Every such bean
gets each change, without the `AuthInterceptor`. A bot that writes to people on its own (digests, reminders)
can stop writing to someone who blocked it.

An `UpdateHandler` and a `BotMembershipHandler` return a `Publisher<?>` too, of Telegram methods, `Screen`s or
`Response`s, run as a command's are, so a handler may answer with `Mono.just(Response.send(screen))` or just
`Mono.just(screen)`; a `Screen` runs as `Response.onCard`, so on a tap on an inline message it edits that message
and otherwise sends a new one. A handler that fails is handled as before: on a message the failure is a command's
error, on any other update it is logged and its result dropped.

Telegram sends every kind of update except `chat_member`, `message_reaction` and `message_reaction_count`
unless asked: set `sessionbot.telegram.allowed-updates` to the kinds you want. The list replaces Telegram's
default, so keep `message` and `callback_query` in it (a list without them is logged as a warning: no command
or tap would arrive). To change the rest of the request (its limit or timeout), declare your own
`GetUpdatesFactory` bean. An app that declares its own `TelegramBotsLongPollingApplication` registers the bot
itself, so it passes the `GetUpdatesFactory` to `registerBot` for these to apply.

## Refusals

A command that refuses (not allowed, gone, already done) fails with a `Refusal`, and the starter shows it where the
person is looking:

```java
@OnCommand(value = "parent", description = "Make a member a parent")
public Mono<Screen> makeParent(@Parameter("member") String member) {
    return family.isAdult(member)
        ? family.makeParent(member).thenReturn(Screen.of(Text.of(member, " is a parent now.")))
        : Mono.error(new Refusal("Only an adult of this family can be a parent."));
}
```

- **On a tap:** a toast for up to 40 UTF-16 units (an emoji takes two), an alert for up to 200, inside the tap's
  timeout. A longer text is a message with a close button that stays until it is closed; outside a private chat
  only the tapper sees it. The card stays as it is. A refusal that comes after `callback-answer-timeout` is shown as
  a late answer is (see Parameters). On a tap of an inline message, a longer text is dropped with a warning: there
  is no chat to show it in.
- **On a typed command, answer or text:** a reply to it with a close button. It deletes itself after
  `sessionbot.telegram.refusal-ttl` (1 minute); `refusal-ttl: 0` keeps it until it is closed. In a private group
  conversation only its member sees it.
- **The conversation ends.** In a private chat its prompts are deleted, as a group's are; the card and the person's
  own messages stay.
- **Logged at INFO** with its text and without a stack trace, since it is no failure. A refused text, photo or
  other update outside a command keeps the updates queued behind it.

The text is plain (`new Refusal("…")`) or a `Text` whose labels are resolved in the viewer's language
(`new Refusal(Text.t("refusal.adultOnly", member))`). Either way it is shown without markup: a tap's answer takes
none.

An app maps its own exceptions in one place: an `ErrorHandler` may answer with a `Refusal` or a `Response` as well
as with a Telegram method. Its handler is found through the cause chain of the error the command failed with.

```java
@Component
class ApiRefusals implements ErrorHandler<ApiException> {
    public Mono<Refusal> handle(ApiException error) {
        return Mono.just(new Refusal(Text.t("refusal." + error.getCode())));
    }
}
```

A `Response` re-renders the card as well, say for a list that was deleted:
`Mono.just(Response.onCard(gone).alert("This list was deleted."))`. Only a handler for `Refusal` or a subclass takes
a `Refusal`; a catch-all `ErrorHandler<RuntimeException>` does not hide it. A label the bundle lacks shows the
generic error instead, with a warning naming the key.

A `CommandGuard` that fails with a `Refusal` denies the command, as any guard error does, and the
`GuardDeniedHandler` answers: a guard is asked for `/help` and the menus too, where nothing could show it.

## Authentication

`AuthInterceptor.intercept(CommandContext) -> Mono<Boolean>` gates every command before it runs. The
default bean allows everything; a consuming app supplies its own to enforce membership, roles, and
so on:

```java
@Bean
AuthInterceptor authInterceptor(MyUserService users) {
    return context -> users.isKnown(context.getCommandUpdate().getFrom());
}
```

`sessionbot.telegram.permit-commands` (empty by default) lists commands that skip the interceptor
entirely — typically an entry-point command that has to run before the caller can be recognized at
all. It does **not** bypass command guards (below): a permitted command still gets refused if a
guard denies it. A bot whose `/start` must admit unknown callers sets
`permit-commands: [start]`.

## Command guards

A guard restricts a command to callers a `CommandGuard` permits:

```java
public interface CommandGuard {
    Mono<Boolean> permits(GuardContext context);
}
```

Attach a guard to a command's bean, which guards every command and action on it:

```java
@Component
@Guarded(AdminGuard.class)
public class AdminCommands { /* @OnCommand methods */ }
```

or name it once as a meta-annotation:

```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Guarded(AdminGuard.class)
public @interface AdminOnly { }

@Component
@AdminOnly
public class AdminCommands { /* @OnCommand methods */ }
```

Several `@Guarded` found on one command — direct and/or through meta-annotations — combine with
**AND**, de-duplicated, so a repeated guard is only evaluated once. `CommandGuard`s are resolved as
Spring beans: a command guarded by a type with no matching bean fails application **startup**, not a
later request.

Guards run after the `AuthInterceptor`, and on every update of the command's conversation, not just
the first — so revoking access takes effect on the caller's very next tap. An error or an empty
result from a guard is treated as a denial, the same as returning `false`.

That ordering does not hold for the fallback `/help` that answers a non-command update (plain text,
a sticker, a photo no `PhotoHandler` takes) with no active conversation and no matching handler: that path never runs the
`AuthInterceptor`, so a guard filtering `/help`'s command list sees the raw Telegram sender, not the
name the interceptor would otherwise have normalized it to. A bot with a `ReplyHandler` bean runs the
`AuthInterceptor` on every bare text before the first `claim`, so there an unauthorized sender's text
ends in the auth refusal and not in `/help`; in such a bot the interceptor has also run before
`/help` answers an authorized sender's unclaimed text.

When a guard denies, the configured `GuardDeniedHandler` answers instead of the command running. The
default (`HelpGuardDeniedHandler`) answers as it would to an unknown command — but the conversation
is closed afterwards, so a follow-up plain text message reaches the `TextHandler` instead of
producing `/help` again. Override it for an explicit refusal:

```java
@Bean
GuardDeniedHandler guardDeniedHandler() {
    return context -> Mono.just(SendMessage.builder()
        .chatId(context.getChatId())
        .text("You don't have access to that.")
        .build());
}
```

## Per-chat menus

The command list Telegram shows by default omits every guarded command, since a guard is evaluated
per caller while the default menu is shared by every chat. To give one chat a menu that also lists
the guarded commands its caller may use, call `CommandMenuService`:

```java
commandMenuService.refresh(chatId, user); // sets a chat-scoped menu, or clears it if nothing extra applies
commandMenuService.reset(chatId);         // drops the chat-scoped menu, falling back to the default
```

The library never calls `CommandMenuService` itself — the application decides when a chat's menu
should change (at startup, after a role change, ...). Call it once the context has started (on
`ApplicationReadyEvent`, say): the `@OnCommand` commands are registered after the beans are created, so a menu
set from a `@PostConstruct` lacks them. `refresh` evaluates every guard with
`chatType = "private"`, because per-chat menus are meant for private chats; group-chat scopes are
out of scope for now. Telegram clients also cache the command menu, so a change may take a moment to
show; access never depends on the menu, since guards are re-checked on every call regardless of what
the menu currently displays.

## Group chats

In a group, Telegram delivers commands as `/order@MyBot`. The bot runs a command addressed to its
own `bot-username` (case-insensitive) or to no one, and ignores one addressed to another bot — no
reply, no `/help`.

In a group or supergroup, a conversation belongs to the member who started it. Several members can run
commands at once, each in their own conversation; only its member's replies and taps continue it, so the
`AuthInterceptor` and command guards always judge the member who acts. A private chat works as before.

- **Answers are replies.** A typed answer is a reply to the member's prompt. A prompt without a keyboard of
  its own is sent as a reply to the member's message with a `ForceReply` for that member only, so their reply
  field opens by itself; a prompt with an inline keyboard keeps it, and a typed answer is then a reply by hand.
  This works with the bot's privacy mode on, which delivers only commands and replies to the bot.
- **Someone else's prompt.** A tap on another member's prompt changes nothing and is answered "This question
  is for another member"; a button of a conversation that ended is answered "This button is out of date". A
  reply to another member's prompt is ignored.
- **What the bot leaves alone.** Group messages that are neither a command nor a reply to the bot, service
  messages included, never reach a conversation, a text handler, the text router or `/help`: they go only to
  an `UpdateHandler` that supports them, and are dropped at intake without one. This holds for the contact,
  document and photo handlers too: a bot with privacy mode off that collects such group messages takes them
  with an `UpdateHandler`. A `/command` that names no bot and is not one of the bot's commands is ignored,
  since it may be meant for another bot, and the default answer to a guard's denial sends nothing when the
  denied command names no bot. A reply to a message of the bot that asked nothing is handled as any message
  outside a command, and the member's own conversation stays as it was.
- **Clean-up.** However a member's conversation ends (completed, replaced by their new command, denied,
  failed, or idle for `chat-idle-ttl` without their update), its prompts are deleted, and only them: the
  members' own messages stay. A command tapped on the member's own prompt keeps that prompt, which it may
  edit. A member's failure is answered by the error handlers and ends only their conversation.

Limits: prompts are not placed in a member's forum topic; anonymous admins all send as one user and share one
conversation; the command menu is per chat, not per member; anyone may tap a self-deleting message's close
button; a chat's updates are handled one at a time, and an active group holds a `max-concurrent-chats` slot
until it is quiet for `chat-idle-ttl`, so a bot in many busy groups may need a higher `max-concurrent-chats`.

## Private commands and screens

In a group, a command can run so that only the member who uses it sees it. Mark it in the menu:

```java
@OnCommand(value = "balance", description = "My balance", ephemeral = true)
```

Telegram marks the command in the group's menu. Picked from the menu, or from the suggestions Telegram shows
while the member types `/`, it reaches the bot as an ephemeral message, which only that member and the bot
see, and its whole conversation stays private: the prompts, the member's answers and the result are shown to
that member only, and the others see nothing. The same command typed by hand reaches the bot as an ordinary
message and runs publicly. A tap on a button of an ephemeral message, one the bot sent itself included,
opens or continues a private conversation too. `CommandContext.isEphemeral()` says whether a conversation is
private. Private chats are unchanged: `ephemeral` does nothing there.

A private conversation sends what its command returns to the member only, as a reply to their tap or to
their ephemeral message, and its prompts open the member's reply field. Telegram accepts such a reply for
about 15 seconds after the tap or the message; after that, or when the member acted publicly, a private
message needs the bot to be an admin of the group. A message Telegram refuses to send privately is logged
and not sent, and so is one that cannot be private (an album, a poll, a forwarded or copied message): what a
private conversation returns never posts in the group. A message for another chat, such as the member's
private chat with the bot, goes out as built. Edits, deletes and answers to the tap act on the message they
name; when the message to edit is gone, the screen is sent to the member only, and a public card that cannot
show it (one of another kind, or a screen no edit makes) stays as the group sees it instead of being
replaced.

What your own code sends through `MessageSender`, `SelfDeletingMessages` or `ScreenSender.send(chatId, …)`
goes out as built, during a private conversation too: send from a command with
`ScreenSender.sendEphemeral(context, …)`, or check `CommandContext.isEphemeral()`.

A command that runs publicly can show a screen to one member only:

- `Response.sendEphemeral(screen)` sends it only to the member who acts, as above.
- `Response.onCardEphemeral(screen)` shows it in place of the card the conversation was opened from, for the
  tapper only, when the member tapped that card: the others still see the card as it was. An ephemeral card
  is edited instead. Otherwise it sends the screen as `sendEphemeral` does.
- `ScreenSender.sendEphemeral(context, screen)` does the same from your own code and emits the `MessageRef`
  of the message sent, or completes empty when Telegram refuses it.

In a private chat they behave as `send` and `onCard`; anywhere else (a channel too) they never post for
everyone, and a screen Telegram will not show to the member alone is not sent. In a private conversation,
`Response.send` and `onCard` are private already.

An ephemeral message has no message id: `getCallbackMessageId()` is 0 for a tap on an ephemeral card. Code
that edits or deletes the tapped card uses `getCallbackMessageRef()`, which `MessageSender`, `ScreenSender`
and `Response.edit(ref, …)` / `delete(ref)` take.

## Sending from your own code

A command's reply is whatever its method returns. Code outside that reply (a scheduler, a notifier, a
card a command keeps editing) sends through the `MessageSender` bean, which says what happened:

```java
// the id of a card to edit later; a failure must not fail the write that triggered it
sender.send(card).map(Message::getMessageId).onErrorComplete()

// edit the card, or send a fresh one when it is gone
sender.edit(update)
      .onErrorResume(MessageUnavailableException.class, ex -> sender.send(fresh).then())

// tidy up; whatever is already gone, or too old to delete, is fine
sender.delete(chatId, promptIds).onErrorComplete()

// back off when Telegram answers 429
sender.send(message).retryWhen(Retry.from(signals -> signals.concatMap(signal ->
        signal.failure() instanceof TelegramCallException failure && failure.getRetryAfter() != null
                ? Mono.delay(failure.getRetryAfter())
                : Mono.<Long>error(signal.failure()))))
```

`send` takes any method that answers with a `Message` (text, photo, document, ...); `sendMediaGroup`
sends an album; `edit` takes any edit method; `delete` takes one id or many (sent as `deleteMessages`,
100 per call); `execute` takes anything else. Telegram refuses a whole `deleteMessages` call when one
message in it cannot be deleted (a bot message over 48 hours old), so the sender splits a refused call
until only such messages are left: the others are deleted, and the `MessageUnavailableException` that
follows names the kept ids in its method, a `DeleteMessages`.

`sendWithResult` sends like `send` but emits a `SentMessage`, so it also takes a send that gives no
message: a reply only the tapper sees (`callbackOnly()`). Its `ref()` is the sent message's
`MessageRef`, which `delete(ref)` deletes with the right method. A `MessageRef` is a message in a chat
(with its business connection, if any), an ephemeral message only one member of a group sees, or an
inline-mode message, which can be edited but not deleted.

A call completes on success and fails with a `TelegramCallException`, which carries the method, its
chat id, Telegram's error code and description, and `retryAfter` for a 429. Two subtypes say more:

- `MessageUnavailableException`: the message is gone or can no longer be edited or deleted, so
  sending a fresh one is safe; its subtype `MessageKindMismatchException` says the edit was for another
  kind of message (text for a photo, say), which is still there as it was;
- `ChatUnavailableException`: the bot is blocked or removed, or the chat does not exist.

Anything else (a network error, a 5xx, a 429) is a plain `TelegramCallException`: don't assume the
message is gone. An edit that changes nothing ("message is not modified") and a delete of a message
that is already gone complete normally. Each failure is logged once, so a caller need not log it.
This relies on `MessageExecutor.executeOrThrow` letting Telegram's exception through. An app that
declares its own `MessageExecutor` should override `executeOrThrow` as well as `execute`; with only
`execute`, `MessageSender` learns nothing but "no result", so every failure is a plain
`TelegramCallException` and an unchanged edit fails. The starter logs a warning at startup when that
is the case.

A command method may return any of these `Mono`s too, e.g. `return sender.send(card);`. A value a
command returns that is not a Telegram method, such as the `Message` that `send` emits, is skipped,
and the command completes as usual.

Every `Mono` is cold: nothing is sent until it is subscribed. There is no timeout beyond the HTTP
client's own unless you set one: `sender.withTimeout(Duration.ofSeconds(10))` is the same sender with
each call bounded, for code that must not wait long. A call with no answer in time fails with a plain
`TelegramCallException`, logged once, as one Telegram never answered: the request may still land.
Cancelling a call (a timeout, a `dispose()`) interrupts it, and a failure after that is not reported.

`screens.withTimeout(Duration)` does the same for a `ScreenSender`: each Telegram call it makes is
bounded, an edit and the send it falls back to apart, and a timed-out edit does not fall back to a send.

The sender logs each failed call at WARN. Code that reports its failures itself, say a notice retried
every 30 seconds while Telegram is unreachable, uses `sender.quiet()`: the same sender, with its
failures (a timeout too) logged at DEBUG and returned as before. The starter does the same where it
recovers, so a card it replaces or a message too old to delete leaves no WARN.

### Testing failure handling

To test what your code does when a call fails, stub the sender with a failure from
`io.github.baevkir.sessionbot.testing.TelegramFailures`. Each is built from Telegram's real answer and
typed by the sender's own rules, so the test takes the branch the bot will:

```java
when(sender.edit(update)).thenReturn(Mono.error(TelegramFailures.messageGone(update)));
when(sender.send(card)).thenReturn(Mono.error(TelegramFailures.rateLimited(card, Duration.ofSeconds(7))));
```

It has `messageGone`, `kindMismatch`, `chatGone`, `noAnswer`, `rateLimited`,
`refused(method, code, description)`, and `notModified` and `alreadyDeleted`, which only `execute`
fails with (`edit` and `delete` complete).
`TelegramResponses` gives the same answers as telegrambots throws them, for a test that stubs a
`MessageExecutor` or a `TelegramClient`. Don't build those by hand from a message alone: a
`TelegramApiRequestException` without an error code reads as no answer, whatever its message says.

### Text in HTML messages

Escape text interpolated into a message sent with `ParseMode.HTML` with `TelegramHtml.escape`. It
escapes `&`, `<` and `>`, and only those: Telegram decodes no other named entity, so one a general
HTML escaper emits (`&eacute;`) shows as literal text. `null` becomes an empty string.

```java
SendMessage.builder().chatId(chatId).parseMode(ParseMode.HTML)
        .text("<b>" + TelegramHtml.escape(item.name()) + "</b>").build();
```

### Composing text

`Text` builds a message's text from components and renders it to Telegram HTML, escaped by
construction:

```java
import static io.github.baevkir.sessionbot.text.Text.*;

Text familyCard(FamilyView family, String note) {
    return lines(
        line(bold(family.name()), " · ", t("family.members", family.memberCount())),
        when(family.deletedAt() != null, () -> line("🗑 deleted ", family.deletedAt())),
        each(family.members(), member -> line("• ", link(member.name(), member.url()))),
        note);                                             // null: skipped, no blank line
}

// labels: the BotLabels bean; user: the viewer, whose locale the labels take (null: the bot-wide one)
SendMessage.builder().chatId(chatId).parseMode(ParseMode.HTML)
        .text(labels.html(familyCard(family, note), user)).build();
```

- A part is any object: a string is always text and is escaped, a `Text` is kept, `null` is skipped,
  a collection gives its elements as parts (`lines(rows)` puts each row on its own line) and anything
  else is its `String.valueOf`, escaped.
- `of` and `line` put parts one after another, `lines` on separate lines and `paragraphs` with a
  blank line between them; an empty part leaves no empty line. `when(condition, supplier)` calls the
  supplier only when the condition holds; `each(items, mapper)` puts its parts on separate lines.
- Formatting nests: `bold`, `italic`, `underline`, `strikethrough`, `spoiler`, `blockquote`,
  `link(label, url)`, `mention(label, userId)`. `code(value)`, `pre(value)` and `pre(value, language)`
  take a plain string, since Telegram lets nothing nest inside them.
- `t(key, args)` is a label from the app's message bundle, resolved in the viewer's locale. Its
  pattern is trusted HTML, like the library's own prompts; its arguments are escaped, except a number
  or a `Date`, passed as is for the pattern to format (`{0,number}`), and a `Text`, rendered. A plain
  `{0}` formats a number for the locale too (`2,026`), so write `{0,number,#}` for an id or a year.
  Render a text with labels through `BotLabels.html(text, user)`: `html()` alone fails on an
  unresolved label.
- `trusted(html)` keeps HTML the app vouches for, for presenters that already build HTML.
- `length()` is the visible length, which Telegram counts against its limit (4096 for a message).

Texts built from the same parts are equal, so a test can compare them directly.

### Messages that delete themselves

The `SelfDeletingMessages` bean sends a message that deletes itself after a time-to-live, optionally
with a close button:

```java
// a notice that disappears after five seconds
selfDeletingMessages.send(SendMessage.builder().chatId(chatId).text("Saved").build(), Duration.ofSeconds(5))

// a detail card the person can close, gone after five minutes anyway
selfDeletingMessages.sendClosable(card, Duration.ofMinutes(5))

// a card that stays until closed: add the row to its own keyboard and send it normally
sender.send(SendMessage.builder().chatId(chatId).text(text)
        .replyMarkup(InlineKeyboardMarkup.builder().keyboardRow(selfDeletingMessages.closeRow()).build()).build())

// a screen that disappears after a minute, with a close button in the viewer's language
selfDeletingMessages.send(chatId, Screen.of(Text.of("Saved")).row(Button.close()), viewer, Duration.ofMinutes(1))
```

`send` emits the sent `Message` as soon as Telegram answers and does not wait for the delete; a
failed send fails the `Mono` as `MessageSender.send` does. `sendClosable` adds the close row to the
`SendMessage` it is given, under its inline keyboard (a message with a reply keyboard cannot carry it).
`closeRow()` works on any inline keyboard, with or without a TTL. A `Screen` is rendered as
`ScreenSender.send` renders it, in `viewer`'s language and silent if it is (an album, several messages,
fails; Telegram refuses to delete a dice for a while after it is sent, so a self-deleting dice stays);
`Button.close()` is its close button, labelled in that language too. The close button's callback data is the
reserved `sessionbot:close`; give your own buttons other data. These are ordinary messages everyone in the chat
sees, not Telegram's ephemeral messages.

The timers live in memory: a restart loses the pending deletes, and those messages stay until
someone closes them; the close button keeps working. Its caption is the `button.close` label in the
bot's own language (a message sent outside a command knows no person); override it like any other
label. Telegram deletes a message only within 48 hours of sending it, so closing an older one
removes just the close button and keeps the card and its other buttons. A failed delete is logged by
`MessageSender`, as each of its failures is; a `MessageSender` of your own should log them too.

A tap on the close button is handled before conversations: it never touches a command the person is
in the middle of, needs no authorization (it only deletes a message the person can already see),
and in a group anyone can close.

## Without a token

When `sessionbot.telegram.token` or `bot-username` is not set (blank or `false` counts as not set), the bot does
not start, but the beans an application injects to talk to Telegram still exist, so a test or a local run
starts without mocking them. Nothing reaches Telegram, and a warning at startup says so:

- `MessageSender` and `SelfDeletingMessages` complete every call empty;
- `MessageExecutor.execute` returns `null`, so `executeOrThrow` throws `TelegramApiException` ("No result");
- `OutboundMessageBus` drops what it is sent;
- `CommandMenuService` completes at once;
- `FileDownloader.download` fails with an `IllegalStateException`;
- a screen with a button whose action no `@OnCallback` method takes fails when it is sent, as online.

An application with a bean of its own named like an offline one (`messageSender`, `messageExecutor`, ...)
but of another type can switch the offline beans off with
`spring.autoconfigure.exclude=io.github.baevkir.sessionbot.autoconfigure.SessionBotOfflineAutoConfiguration`.

Commands are not dispatched. To check what a test sends, declare or mock your own `MessageSender`: yours
wins, as it does with a token. A `MessageExecutor` of your own sees only the calls your code makes on it
directly, since the offline `MessageSender` does not go through it.

The commands are still checked as the bot checks them at startup, so a test context fails on a mistake that
would fail the deploy: a `@Parameter` without its placeholder in the template, two methods that tie, two
commands with one name or one named `help`, a misdeclared `@OnCommand` or `@OnCallback` method or a taken action
key, and options declared both ways. Guards and options providers are not looked up, since a test context may
lack beans the bot has: a guard or a provider with no bean still fails only the start with a token.

Since these beans exist with or without a token, a missing `MessageExecutor` or `CommandMenuService` no
longer means the bot is off. Annotate code that runs only with the bot with `@ConditionalOnSessionBot`, the
condition the starter itself uses.

## Configuration reference

| Property | Default | Description |
|---|---|---|
| `sessionbot.telegram.token` | *(required)* | The bot's Telegram API token. |
| `sessionbot.telegram.bot-username` | *(required)* | The bot's Telegram username. |
| `sessionbot.telegram.language` | `en` | Bot-wide language tag for built-in labels (prompts, `/help` chrome, ...). |
| `sessionbot.telegram.time-zone` | *the JVM's zone* | The zone the date and time prompts read today and now in (see Dates and times above). An unknown zone fails startup. |
| `sessionbot.telegram.quick-answers` | `true` | Whether the date and time prompts offer their quick answers; a parameter's own options show either way. |
| `sessionbot.telegram.chat-idle-ttl` | `30m` | Idle period after which an inactive chat's update stream is released. |
| `sessionbot.telegram.max-concurrent-chats` | `256` | Maximum number of chats processed concurrently (per-chat fan-out). |
| `sessionbot.telegram.permit-commands` | *(empty)* | Commands that run without consulting the `AuthInterceptor` (see Authentication above). |
| `sessionbot.telegram.file-timeout` | `15s` | How long each `FileDownloader` attempt waits for Telegram (see Bare updates above). |
| `sessionbot.telegram.callback-answer-timeout` | `3s` | How long a button tap may take before it is answered anyway, so its button stops spinning. |
| `sessionbot.telegram.refusal-ttl` | `1m` | How long the reply that shows a refusal of a typed message stays. `0` keeps it until it is closed (see Refusals above). |
| `sessionbot.telegram.late-answer-ttl` | `1m` | How long the message that shows a toast which came after `callback-answer-timeout` stays; an alert's stays until it is closed. `0` drops such an answer, as before 0.11.0 (see Parameters above). |
| `sessionbot.telegram.registration-max-backoff` | `5m` | The longest wait between attempts to register the bot when Telegram is unreachable at startup (the first wait is 5 s and doubles). |
| `sessionbot.telegram.allowed-updates` | *(empty: all but `chat_member` and reactions)* | The kinds of update Telegram sends, by Telegram's names, replacing its default (see Every other update above). An unknown name fails startup. |

Setting `token` and `bot-username` (not blank) is what starts the bot. Without them every property is
still bound, so a malformed value fails startup, but only `language` has an effect: on the offline labels
and the close caption.

## Overriding beans

Nearly every bean `SessionBotAutoConfiguration` declares is `@ConditionalOnMissingBean`, so a
consuming app overrides any of them by simply declaring its own bean of the same type — or, for the
name-qualified ones below, the same bean name:

- By type: `TelegramClient`, `TelegramBotsLongPollingApplication`, `GetUpdatesFactory`, `MessageExecutor`, `MessageSender`, `ScreenSender`,
  `SelfDeletingMessages`, `FileDownloader`,
  `OutboundMessageBus`, `GuardDeniedHandler`, `CommandMenuService`, `InboundUpdateBus`,
  `AuthInterceptor`, `LocaleProvider`, `BotLabels`. (`HelpCommand` and `CommandsFactory` are
  internal and no longer overridable beans; to change the reply to unknown or refused commands
  override `GuardDeniedHandler`, or handle plain text with a `TextHandler`.)
- By name: the built-in `ParameterRenderer`s (`defaultParameterRenderer`, `textParameterRenderer`,
  `booleanParameterRenderer`, `dateParameterRenderer`, `timeParameterRenderer`; each replaced by a
  `ParameterRenderer`), the default
  `ErrorHandler`s (`botCommandErrorHandler`, `botAuthErrorHandler`) and
  `sessionbotLabelsMessageSource` (the `MessageSource` backing built-in labels).

When a command throws, the default `botCommandErrorHandler` logs the error and replies with a
generic, localized "something went wrong" — never the exception's own message, which may expose
internals. To show a user a specific reply, declare an `ErrorHandler<YourException>` bean; a handler
also covers subclasses of its exception type, and the most specific one wins. It may answer with a `Refusal` or a
`Response` (see Refusals above), which is shown in the conversation the command failed in.

A `CommandGuard` is not one of these beans — it is resolved by the type named in `@Guarded`, so it
only needs to exist, under any bean name.

An app that declares its own `TelegramBotsLongPollingApplication` registers the bot itself. Register it
once the context has started (an `ApplicationReadyEvent` listener, say), not when the bean is created:
the `@OnCallback` handlers are registered only after every singleton exists, so a tap that arrives
earlier finds no action and gets the reply to an unknown command.

## Releases & support

- **Rhythm.** A minor release every 4–6 weeks. What is planned is in the
  [milestones](https://github.com/baevkir/sessionbot-telegram-spring-boot-starter/milestones), every
  change is in [CHANGELOG.md](CHANGELOG.md), and every release has its notes on the
  [Releases](https://github.com/baevkir/sessionbot-telegram-spring-boot-starter/releases) page.
- **Versions.** The project follows [semantic versioning](https://semver.org). Before 1.0 a minor
  release may still change the public API; each such change is listed under "Breaking changes and
  migration" in the CHANGELOG. Anything under `io.github.baevkir.sessionbot.internal` may change in
  any release.
- **Fixes** go into the latest release only: in the next minor release, or in a patch release when a
  bug breaks running bots.
- **Platform.** Each release supports the Java and Spring Boot versions under
  [Requirements](#requirements), today Java 25 and Spring Boot 4.2.
- **Contact.** Questions, bugs and ideas go to
  [GitHub issues](https://github.com/baevkir/sessionbot-telegram-spring-boot-starter/issues). Report a
  vulnerability privately, as [SECURITY.md](SECURITY.md) describes.

## License

MIT — see [LICENSE](LICENSE).
