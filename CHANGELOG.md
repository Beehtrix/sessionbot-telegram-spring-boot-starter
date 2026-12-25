# Changelog

## 0.11.0 — unreleased

### Added

- `@OnCommand(arguments = …)` takes a template in `@CommandMethod`'s syntax (#144), so a command's methods can be
  branches picked by a literal (`buy&{product}`, `deliver`). A method without it keeps the template made from its
  `@Parameter`s, and only those methods must differ in their number of `@Parameter`s. Earlier answers no template
  matches are dropped and the command starts afresh, with the step's own answer, so a branch typed after a wrong
  one is taken.
- `@CommandFallback("name")` on a method of the bean that declares `@OnCommand("name")` is that command's fallback
  (#144). It gets the calls no template matches, as a `@BotCommand`'s does. A nameless one still belongs to the
  `@BotCommand` class it is on, which may also give its own name.
- `@Resolved` parameters of the app's own types (#170): an `ArgumentResolver<T>` bean resolves `T` once when a
  command, fallback or action method that takes `@Resolved T` runs; `@Resolved Optional<T>` takes an empty result.
  Startup fails on two resolvers of one type, a resolver whose type it cannot read, a generic type on either side,
  a misplaced `@Resolved`, and, with a token, on a `@Resolved` type without a resolver.
- `Refusal` (#171): a command or handler that fails with one, or whose error an `ErrorHandler` answers with one, has
  it shown where the person looks.
  - On a tap, a toast for up to 40 characters, an alert for up to 200, and a message that stays until closed for
    more.
  - On a typed message, a reply that deletes itself after `sessionbot.telegram.refusal-ttl` (1 minute).
  - The conversation ends; in a private chat its prompts are deleted. It is logged at INFO without a stack trace.
- `Text.plain()`: a text as Telegram shows it, without markup.

### Changed

- A nameless `@CommandFallback` on a bean with `@OnCommand` methods that is no `@BotCommand` fails startup (#144); it
  was ignored. Name the command it falls back for: `@CommandFallback("name")`.
- `/help` and the menus list the commands of both kinds in one order (#167): the beans as Spring orders an injected
  `List` (`@Order`, `@Priority`, `Ordered` or the definition's order attribute, then registration), each bean's
  commands in declaration order. The `@OnCommand` commands were listed after every `@BotCommand`. An app with one
  kind of command and no order on its command beans keeps its menu. A starter places its commands with `@Order` on
  its bean; an app moves a bean it does not own with the order attribute of its definition.
- A toast or alert that comes after `callback-answer-timeout` is shown as a message with a close button instead of
  being dropped (#172).
  - In a private chat it is a plain message.
  - Elsewhere only the tapper sees it: within ~15 s of the tap, or later if the bot is an admin.
  - A toast's message deletes itself after `sessionbot.telegram.late-answer-ttl` (1 minute); an alert's stays until
    it is closed.
  - `late-answer-ttl: 0` keeps the old behaviour.
- `ErrorHandler.handle` returns `Mono<?>` (#171): a Telegram method, a `Refusal` or a `Response`. An existing handler
  compiles as it is; code that calls `handle` itself gets a `Mono<?>`.
- A failed command or handler in a private chat is answered in its conversation, before its tap is answered, as a
  group's already was (#171). An `ErrorHandler`'s answer to the tap now reaches it. The failure is logged as
  `Dispatch for … in chat … failed` instead of `Handling pipeline error in chat …`. A failed text, photo or other
  update outside a command no longer ends the chat's stream, so the updates queued behind it are kept.

### Deprecated

- `@BotCommand` and `@CommandMethod`, to be removed in 0.12.0 (#166). Use `@OnCommand` instead. To move a command,
  make the class a `@Component`, and turn each `@CommandMethod(arguments = "…")` into
  `@OnCommand(value = "name", arguments = "…")`. The description goes on one method; `hidden` and `ephemeral` go on
  every method. `@Guarded` stays on the class, and `@CommandFallback` becomes `@CommandFallback("name")`. The
  templates stay the same, so buttons already in chats keep working, and the command keeps its place in the menu. A
  build that fails on warnings (`-Werror`, `failOnWarning`) fails on their removal warnings until it moves, or puts
  `@SuppressWarnings("removal")` where they are used.

### Fixed

- A skipped optional parameter stays skipped and `null` once a later answer comes, whatever its type (#160). A date
  or a number was asked again, an enum failed the command, and a `String` was `""` instead of `null`, as it already
  was on the Skip step itself. An empty answer to an optional parameter, from a button or a typed `/cmd?&x`, counts
  as skipped too.

## 0.10.0 — 2026-12-17

### Added

- `ScreenSender.withTimeout(Duration)` is the same screen sender with each Telegram call bounded (#134): an edit and
  the send it falls back to are bounded apart, and a timed-out edit fails the call without sending. A custom
  `ScreenSender` is bounded as a whole call instead.
- Answers addressed by position (#139). A prompt remembers the parameter it asks, so a tap on an older prompt's
  button, or a reply to it, changes that answer and keeps the others, and the current question is sent again.
  `CommandBuilder.at(position)` (`#at:<position>`) makes a button whose answers start at a template position, or,
  without answers, one that asks that position again. Changing a literal of the template picks the method of the
  new one, keeping the answers whose names it shares.
- Parameter renderers that return a screen (#140). A `ScreenParameterRenderer` returns a `Response`, run as a
  command's is; every message it shows is the parameter's prompt. A message it sends is deleted when the
  conversation ends, a message it edits stays unless the conversation sent it, so a prompt can turn the card the
  conversation was opened from into the question and the command show its result on the same card. When the
  prompt's `onCard` has to send a message instead, as after a typed command, that message becomes the conversation's
  card.
- Quick answers in the date and time prompts (#141): Today, Tomorrow and the day after tomorrow above the calendar,
  Now, 09:00, 12:00 and 18:00 above the hour grid, in the viewer's language. `sessionbot.telegram.quick-answers=false`
  turns them off. `sessionbot.telegram.time-zone` (default the JVM's zone) decides what today and now are, for the
  calendar too. `DateParameterRenderer` and `TimeParameterRenderer` take a `Clock` and the switch in a new
  constructor; the old one keeps the JVM's zone and the quick answers.
- Forms (#142). `@Form` on a parameter record asks its missing components all at once, each in its own message;
  they are answered in any order, an answered one shows `Field: value` with a Change button, and the command runs
  once every field is answered or skipped. Labels `form.value`, `form.change` and `form.skipped`.
- `TextHandler`, `PhotoHandler`, `DocumentHandler`, `ContactHandler`, `UpdateHandler` and `BotMembershipHandler`
  return a `Publisher<?>` of Telegram methods, `Screen`s or `Response`s, run as a command's are (#135). A `Screen`
  runs as `Response.onCard`, so on a tap on an inline message it edits that message and otherwise sends a new one;
  any other element is skipped. Code that calls a handler through its interface may need a cast.

### Changed

- Every date and time prompt shows the quick answers after an upgrade (#141); `sessionbot.telegram.quick-answers=false`
  turns them off in the starter's renderers. A `DateParameterRenderer` or `TimeParameterRenderer` the app builds
  itself ignores both settings: pass the `Clock` and `false` to its new constructor.
- A date or time parameter's options show in its prompt, in place of the quick answers (#141). They were ignored.
- Without a token, a screen with a button whose action no `@OnCallback` method takes fails as online (#136). It was
  rendered, so the mistake passed tests and failed only in production. Register the handler in the test's context, or
  drop the button.
- A command in the menu (a `@BotCommand` not `hidden`) without a description, with a name other than 1 to 32
  lowercase Latin letters, digits or underscores, or with a description over 256 characters, fails startup, naming
  its class (#130). It fails without a token too, so an app's test contexts fail with it. Telegram refused the whole
  menu for one such entry and kept the menu it had, so the bot's menu went stale. A `{key}` label is not measured.
  An `@OnCommand` description over 256 characters fails startup the same way. Give each such command a description,
  shorten it, rename it, or make it `hidden = true`.
- `@Rendering(type)` accepts any class: a `ParameterRenderer` or a `ScreenParameterRenderer`; another type fails
  startup. An app's `defaultParameterRenderer` bean must be a `ParameterRenderer`, and fails startup otherwise.
- A tap on an older prompt changes that prompt's answer. It was taken as the answer to the current question, which
  was a bug.
- A rejected answer no longer drops the answers after it: it is asked again on its own.
- `CommandContext.getAnswers()` may contain `null`, at a position not answered yet.
- A template whose placeholder without `@Parameter` comes before an asked one no longer shifts the answer into the
  wrong slot.

### Fixed

- A bot started while Telegram is unreachable no longer fails the context and exits (#149): registration is retried
  in the background, waiting 5 s and doubling up to `sessionbot.telegram.registration-max-backoff` (5 m), with one
  WARN for the failure streak and one INFO once registered. A wrong token (401 or 404) still fails startup, and a
  bot not yet registered is not unregistered at stop. The default menu is sent again once registration succeeds.

## 0.9.0 — 2026-12-12

### Added

- `@OnCommand("name")` makes a command of a method on any bean (#69), as `@OnCallback` does for an action, with
  `description`, `hidden` and `ephemeral` as on `@BotCommand`. The methods of one bean that share a name are one
  command, told apart by their number of `@Parameter`s, so `/start` and a deep link's `/start CODE` can be two
  methods. A button with more answers than the most `@Parameter`s, left from an older command, starts it afresh.
  It is listed after the `@BotCommand`s, in declaration order, and guards on the bean's class apply; a subclass that
  overrides the method keeps the command. A bad name, two methods with the same number of `@Parameter`s, two
  `@Parameter`s of one name, methods that disagree on `hidden`, `ephemeral` or the description, a command in the
  menu without a description, or a name already taken fails startup, without a token too.
- Parameter records (#138): a method may take a record in place of its `@Parameter`s, each component an answer
  with its own `@Parameter` (name, display name, renderer, options) on the component, or every default without
  one. The components are bound, asked, checked and asked again one by one in `@CommandMethod`, `@OnCommand` and
  `@OnCallback` methods, and the record is built through its canonical constructor once each has its answer; an
  exception it throws goes to the `ErrorHandler`s. A record with `@Parameter`, or a `@CallbackAction`, stays one
  value. A component and another answer of one name, an optional primitive component, a generic record, a
  component of an injected type, a component that is itself a record and has no `@Parameter` (records do not
  nest), or a `@CommandFallback` taking a record fails startup.

### Changed

- The default command menu is sent once the context has started instead of when the bot bean is created (#69), so
  it lists the `@OnCommand` commands. Set a per-chat menu with `CommandMenuService` after the start as well, on
  `ApplicationReadyEvent` say: one set from a `@PostConstruct` lacks them.

### Fixed

- A `@CommandMethod` whose `@Parameter`s are declared in another order than their placeholders binds a prompted
  answer to the parameter it asked for (#137). It asked in declaration order while the answer took the template's
  next position, so `buy&{count}&{product}` with `product` declared first asked for the product and bound it to
  `{count}`: two `String`s swapped silently, another type was re-asked as invalid. Missing answers are now asked in
  the template's order; a method whose orders agree, and every `@OnCommand` and `@OnCallback`, is unchanged.

## 0.8.0 — 2026-12-11

### Added

- `ScreenSender.edit(ref, screen, viewer)` and `edit(chatId, messageId, screen, viewer)` only edit (#111): they
  complete empty, an unchanged message too, and fail with the `MessageUnavailableException` of a message that is
  gone or cannot be edited instead of sending a new one, as `show` does.
- `SelfDeletingMessages.send(chatId, screen, viewer, ttl)` sends a screen that deletes itself after the TTL (#111),
  rendered as `ScreenSender.send` renders it; `Button.close()` gives it a close button in the viewer's language.
  Both are default methods that fail with `UnsupportedOperationException`, so an app's own `ScreenSender` or
  `SelfDeletingMessages` still compiles.
- `@CommandFallback` marks the method of a command that takes every call no `@CommandMethod` template matches
  (#110), such as a tap on a button from before the templates changed, instead of the "options are not supported"
  prompt. It takes what a command method takes except `@Parameter`s. Two of them in a command, one that is also a
  `@CommandMethod`, or one with a `@Parameter` fails startup.
- `CallbackActions.fit(action, text)` fits free text into a `@CallbackAction` record (#113). It builds the action
  with the longest start of the text whose callback data stays within 64 bytes, measured as `Button.of` encodes
  it, and cuts between characters, so a flag or a joined emoji stays whole. It logs nothing while it searches.
- Screens of files (#68): `Screen.photo`, `document`, `video`, `animation`, `audio` and `voice`, with an optional
  caption of up to 1024 characters, and `videoNote` and `sticker`, each of a `Media` (`id`, `url` or `bytes`). Every
  `Response` step and `ScreenSender` method takes them. An edit uses the method the new screen needs, so a text
  card becomes a photo in place; a card of another kind, or a screen no edit makes, is replaced by a new message and
  then deleted, once dropping its keyboard proves it is the bot's own. `Screen.caption(text)` changes only a card's
  caption and `Screen.unchanged()` only its keyboard; both only edit.
- Album screens (#68): `Screen.album(items...)` of 2 to 10 photo and video, document, or audio screens, each with its
  own caption and no keyboard, silent when it or any item is. It is only sent: `Response.send`, `ScreenSender.send`
  (emitting the first message) and `ScreenSender.sendAlbum(chatId, album, viewer)`, a default method emitting every
  message, so each can be shown a screen of its own later. On a card it fails with `IllegalArgumentException`; a private
  send of one is dropped with a WARN outside a private chat, as Telegram sends no album privately.
- Place, contact, dice and poll screens (#68): `Screen.location`, `liveLocation` (60 seconds to 24 hours), `venue`,
  `contact`, `dice()` / `dice(emoji)`, and `poll(question, options)` of 2 to 12 options with `.anonymous(boolean)`.
  A live location card is moved in place (`MessageRef.editLiveLocation`; an ephemeral one has none and is replaced);
  any other of them replaces a card. A private send of a dice or a poll is dropped with a WARN outside a private
  chat, as Telegram sends neither privately.
- `MessageKindMismatchException`, a `MessageUnavailableException`, for an edit Telegram refuses because the message
  is of another kind (#68), and `TelegramFailures.kindMismatch` / `TelegramResponses.kindMismatch` for tests.
- `MessageRef.editMedia` and `editCaption` build the edit of a message's file and of its caption (#68), for a chat,
  business, ephemeral or inline-mode message.
- `MessageSender.quiet()` is the same sender with its failures logged at DEBUG (#118), for a caller that reports
  them itself, such as one that retries a notice on a schedule; the failures it returns are the same. With
  `withTimeout`, in either order, its timeouts are DEBUG too. An app's own `MessageSender` returns itself.

### Changed

- A text screen shown on a card that is a photo or another file replaces it (#68): the text is sent and the card
  deleted. It used to fail with a plain `TelegramCallException`, logged, and leave the card.
- A `MessageSender` edit Telegram refuses because the message is of another kind fails with
  `MessageKindMismatchException` (#68), a `MessageUnavailableException`, instead of a plain `TelegramCallException`,
  so a `catch (MessageUnavailableException)` now takes it.
- A refusal the starter recovers from is no longer a WARN (#118): a card of another kind it replaces, one gone or
  not editable it sends anew, a private reply it retries standalone, and a message too old to delete whose
  keyboard it drops are logged at DEBUG. A refusal it does not recover from is still one WARN.

### Fixed

- `MessageSender.delete(chatId, ids)` deletes every message it can when Telegram keeps one, such as a bot message
  over 48 hours old (#124). Telegram refuses a whole `deleteMessages` call for one such id and deletes none of the
  others, so the sender splits a refused call in halves until only the kept messages are left, and the later
  chunks still go. It then fails once with a `MessageUnavailableException` whose method is a `DeleteMessages` of
  the ids kept. It used to fail at the first such chunk, with nothing in it or after it deleted.

## 0.7.0 — 2026-12-08

### Added

- `Screen.silent()` sends a screen without a sound, as Telegram's `disable_notification` (#98): `Response.send`,
  `ScreenSender.send`, the private sends, and the new message `onCard`, `edit` and `show` send when the card cannot
  be edited. Edits never notify, so they are unchanged. The flag is part of the screen's equality.
- `MessageSender.withTimeout(Duration)` is the same sender with each call bounded (#100): a call with no answer in
  time fails with a plain `TelegramCallException`, with no error code, logged once, and may still have landed. The
  offline sender returns itself, and the `MessageSender` bean keeps no timeout of its own.
- Package `io.github.baevkir.sessionbot.testing`, for an app's tests of its failure handling (#102):
  `TelegramFailures` gives each failure a `MessageSender` call ends with (`messageGone`, `chatGone`, `noAnswer`,
  `rateLimited`, `refused`, `notModified`, `alreadyDeleted`), read from Telegram's answer by the sender's own rules,
  and `TelegramResponses` the same answers as telegrambots throws them.

### Changed

- A context without a token runs the startup checks of the commands and `@OnCallback` actions too (#107), so a test
  context fails where the deploy would: templates, parameter options, `@OnCallback` declarations, command names and
  action keys. Guards and options providers are not looked up offline, since a test context may lack their beans; a
  missing one still fails only the start with a token. A context whose bot starts with a token also starts without.
- `CommandMenuService`'s constructor takes a `Supplier<CommandsFactory>` (#101), so that a command may depend on the
  service. A subclass that passes `null`, as a test double does, is unchanged.

### Fixed

- An `ErrorHandler` may depend on `MessageSender`, `SelfDeletingMessages` or `ScreenSender`, and a `@BotCommand` on
  `CommandMenuService` (#101). Before, a bot with a token failed to start with `BeanCurrentlyInCreationException`,
  though the same app started without one.
- A callback-only reply (only the tapper sees it: `callback_query_id` and no `receiver_user_id`) no longer fails
  though Telegram delivered it (#99): `sendWithResult` emits a `SentMessage` whose `callbackOnly()` is true, and a
  command's callback-only result logs no error. telegrambots 10.4.0 cannot read Telegram's answer
  (rubenlagus/TelegramBots#1625), so the message it holds is lost: set `receiver_user_id` to get it.
- A `MessageSender` call that is cancelled, by a `.timeout(...)` or a `dispose()`, and fails afterwards no longer
  logs a WARN with its trace and Reactor's "Operator called default onErrorDropped" ERROR: it logs at DEBUG.

## 0.6.0 — 2026-12-07

### Changed

- **Group chats work per member** (#90). In a group, a conversation belongs to the member who started it, several
  members run commands at once, and the checks judge whoever acts. A typed answer is a reply to the member's
  prompt, which opens the reply field for them with a selective `ForceReply`. A tap on another member's prompt
  gets a short answer and changes nothing. Group messages that are neither a command nor a reply to the bot no
  longer reach the contact, document, photo and text handlers, the text router or `/help`: a bot with privacy
  mode off that needs them takes them with an `UpdateHandler`. An unknown `/command` that names no bot is
  ignored. A conversation's prompts are deleted however it ends, and a member's failure ends only their
  conversation. A group's stream no longer ends when a conversation closes, so a custom `InboundUpdateBus`
  should time out idle chat streams, as its javadoc asks. Private chats are unchanged.
- **Breaking:** `EphemeralMessages` is now `SelfDeletingMessages` (bean `selfDeletingMessages`), so it is not confused
  with Telegram's ephemeral messages, which only one member of a group sees (#91). Rename the type where you inject
  or override it. Behaviour, the close button and the buttons already in chats are unchanged.
- A Mockito mock of `MessageSender` keeps working: the starter still sends and deletes a plain chat message
  through `send` and `delete(chatId, messageId)` (#89). Stub `sendWithResult` for a callback-only reply and
  `delete(MessageRef)` for an ephemeral or business message; unstubbed, they return `null`. A `MessageSender` of
  your own keeps working through their defaults.
- `Response.Step` has two more kinds, `Show` and `Remove` (#89): a `switch` over the steps without a `default`
  must handle them.
- A callback-only reply a command or handler returns is sent (#89) instead of refused.
  `MessageExecutor.executeOrThrow` still refuses one, pointing at `sendOrThrow`.
- A tap on an ephemeral card the app sent itself (#89) opens a private conversation, so what the command sends
  back is shown to the tapper only (#80). `UpdateWrapper.getMessageId()` is empty for an ephemeral message, whose
  message id is always 0.
- `Response.Step` has two more kinds for #80, `SendEphemeral` and `OnCardEphemeral`.
- `ScreenSender.onCard` and `Response.onCard` on an ephemeral card edit it, and a gone one is sent anew to its
  receiver only, never to the whole group (#89).
- Self-deleting messages, the close button and a command's clean-up delete a message of any kind with its own
  method: an ephemeral one with `deleteEphemeralMessage`, a business one with `deleteBusinessMessages` (#89).
  `SelfDeletingMessages.send` of a callback-only reply completes empty. A prompt whose ephemeral fields contradict
  each other is logged and left in the chat.

### Added

- **Private commands** (#80). `@BotCommand(ephemeral = true)` marks a command ephemeral in the menu; picked from
  it in a group, the command reaches the bot as an ephemeral message and its whole conversation, prompts,
  answers and result, is shown to that member only. Typed by hand, it runs publicly. A private message is a reply
  to the member's tap or ephemeral message within about 15 seconds, else it needs the bot to be an admin; one
  Telegram refuses, or one that cannot be private (an album, a poll), is logged and not sent. A message for
  another chat goes out as built.
  `CommandContext.isEphemeral()` says whether a conversation is private.
- **Private screens** (#80). `Response.sendEphemeral`, `Response.onCardEphemeral` and
  `ScreenSender.sendEphemeral` show a screen to the member who acts only; `onCardEphemeral` on a tap of a public
  card shows it in place of the card for the tapper alone. In a private chat they are `send` and `onCard`.
- **`MessageRef` and `SentMessage`** (#89). A `MessageRef` addresses a message for edits and deletes: one in a
  chat (with its business connection, if any), an ephemeral one only one member sees, or an inline-mode one. A
  `SentMessage` is what a send gave: the message and its ref, or a callback-only success without one.
- **`MessageExecutor.sendOrThrow`, `MessageSender.sendWithResult` and `MessageSender.delete(MessageRef)`** (#89):
  send a message, including a reply only the tapper sees, and delete any kind of message by its ref.
- **`CommandContext.getCallbackMessageRef()` and `getOpeningCallbackMessageRef()`** (#89): the ref of the tapped
  message, of any kind, including an inline-mode or ephemeral one, which has no message id.
- **`ScreenSender.show(MessageRef, …)` and `showOnCard`** (#89): show a screen on a message of any kind and emit
  the ref of where it ended up. An app's own `ScreenSender` gets defaults that cover a plain chat message.
- **`Response.edit(MessageRef, Screen)` and `Response.delete(MessageRef...)`** (#89): edit or delete a message of
  any kind. `Response.deleteCard()` deletes an ephemeral card with its own method.

## 0.5.0 — 2026-12-05

### Changed

- **Updates nobody handles** (#84) are dropped on arrival at DEBUG instead of a WARN. A message with no text that
  no handler takes reaches the `UpdateHandler`s before `/help`. `InboundUpdateBus.emit` gets only updates that wait
  in a chat's queue; an app's own bus gets the others (inline queries, payments, …) only once it implements the new
  `emitFree()` and `freeUpdates()`.

- **Only current telegrambots API** (#83). `CommandsSessionBot` is a `DefaultLongPollingUpdateConsumer`, with its
  own intake thread instead of the JVM-wide one of the deprecated `LongPollingSingleThreadUpdateConsumer`; an
  update the inbound bus refuses is logged and dropped. Media messages are sent with
  `TelegramClient.executeWithResult` instead of the deprecated typed `execute` overloads, which also makes
  `SendRichMessage` sendable. A callback-only ephemeral reply is not supported yet (#80) and is refused before it
  is sent. An app that declares its own `TelegramClient` bean must implement `executeWithResult` for media
  sends; without it they fail with a `TelegramApiException` saying so.

### Added

- **Every update reachable** (#84). An `UpdateHandler` bean gets any update the starter does not handle itself:
  edits, reactions, inline queries, payments, join requests, polls, a location or sticker sent outside a
  command. An update that names a chat waits its turn in that chat but never enters its conversation; one that
  does not runs on its own. The `AuthInterceptor` admits the sender unless the handler's
  `requiresAuthorization(update)` says not to. A tap on an inline message is answered like every tap.
- **`BotMembershipHandler`** (#84): the bot was blocked or unblocked by a user, or added to or removed from a
  group or channel.
- **`sessionbot.telegram.allowed-updates`** and a `GetUpdatesFactory` bean (#84): what each poll asks Telegram
  for. A list that leaves out `message` or `callback_query` is logged as a warning.

- **`CommandContext.getCallbackMessageId()` and `getOpeningCallbackMessageId()`** (#74). The id of the
  tapped message and of the card that opened the conversation, for storing it or handing it to a
  service, instead of `getCallbackMessage().map(MaybeInaccessibleMessage::getMessageId)`.

## 0.4.0 — 2026-12-05

### Added

- **`Text`** (#56). Message text composed from components instead of string building and hand
  escaping: `of`, `line`, `lines`, `paragraphs`, `when`, `each`, the formatting tags, `link`,
  `mention`, `code`, `pre` and `trusted`. `html()` renders Telegram HTML and `length()` the visible
  length. A string part is always escaped, a collection gives its elements as parts; texts built
  from the same parts are equal. `t(key, args)` is a label from the app's message bundle, a trusted
  HTML pattern with escaped arguments, rendered in the viewer's locale by the new
  `BotLabels.html(text, user)` (`BotLabels.resolveLabels(text, user)` keeps it a `Text`).
- **Typed button actions** (#47). A record annotated `@CallbackAction("key")` is a button's action and
  an `@OnCallback` method on any bean handles a tap on it, as a hidden command that authorizes, runs
  guards and asks `@Parameter`s like any other. `CommandBuilder.action(record)` builds the callback
  data. A tap on a button whose action no longer decodes gets an "out of date" toast (label
  `action.stale`).

- **Screens and responses** (#54). A `Screen` is a message's text and keyboard as a plain value
  (`Screen.of(text).row(...)`, `grid`, `Keyboard` fragments, `Button.of(label, action)`, `data`, `url`,
  `close`, `raw`). A `@CommandMethod` or `@OnCallback` method may return a `Screen` (shown on the card it
  was opened from) or a `Response` (`onCard`, `send`, `edit`, `deleteCard`, `delete`, `then`, with a
  `toast` or `alert` answering the tap), mixed with raw methods. The library carries them out with
  fallbacks: an unchanged edit succeeds, a card that is gone is sent anew, a message too old to delete
  loses its keyboard. `ScreenSender` does the same from app code and emits the message.

- **`@CommandMethod` templates are checked at startup** (#48). A `@Parameter` with no placeholder of its
  name, or two methods of one command that match the same answers equally (which one ran depended on an
  order the JVM does not define), fails startup, naming the command and the method. A bot with such a
  template no longer starts; before, it failed, or ran either method, only when someone reached it.

### Changed

- **The bot starts polling once the context has started**, after the `@OnCallback` handlers are
  registered, instead of when its `TelegramBotsLongPollingApplication` bean is created, and stops
  polling when the context stops, before any bean is destroyed. An app that declares its own
  application bean still registers the bot itself, and should do so once the context has started.

- **An answer that does not convert is asked again** (#49). A typed `abc` for a `Long` parameter, or a
  date that does not parse, no longer fails the command with the generic error reply and ends the
  conversation: the answer is dropped and the parameter asked again with "Please enter a valid value for
  the field …" (label `param.invalid`). An app whose `ErrorHandler` caught these conversion errors no longer
  gets them.

- **Built with Spring Boot 4.2 and telegrambots 10.4** (from 4.1 and 10.0). The Telegram client comes with
  the starter, so a bot gets telegrambots 10.4 unless it declares its own version; Spring Boot 4.1 works too.

### Fixed

- **No deprecation warning for command bean names** (#65). `@BotCommand`'s `value` is declared the
  `@Component` name with `@AliasFor`, so Spring 7 no longer warns at every start, and a command bean keeps
  its name (the command id) once Spring drops convention-based names.

## 0.3.0 — 2026-12-04

### Added

- **`MessageSender`.** A bean that sends, edits and deletes from an app's own code and says what
  happened: `send` (any method answering with a `Message`), `sendMediaGroup`, `edit`, `delete` (one
  id, or many as `deleteMessages`, 100 per call) and `execute` for anything else. Each `Mono` is cold,
  runs on `boundedElastic`, completes on success and fails with a `TelegramCallException` (the method,
  its chat id, Telegram's error code and description, `retryAfter` for a 429), or with one of its
  subtypes: `MessageUnavailableException` (the message is gone or can no longer be edited or deleted)
  and `ChatUnavailableException` (the bot is blocked or removed, or the chat does not exist). An edit
  that changes nothing and a delete of a message that is already gone complete normally. There is no
  timeout beyond the HTTP client's. The bean is `@ConditionalOnMissingBean`.
- **`MessageExecutor.executeOrThrow`.** A default method that throws a failure instead of returning
  `null`, so its reason reaches the caller. Existing implementations compile and behave as before; the
  default implementation's `execute` logs and returns `null` exactly as it did.

- **`EphemeralMessages`.** A bean that sends a message which deletes itself after a time-to-live:
  `send(method, ttl)`, `sendClosable(message, ttl)` (a close row under its inline keyboard) and
  `closeRow()` for any keyboard. The `Mono` emits the sent message without waiting for the delete,
  and a failed send fails it as `MessageSender.send` does. Timers live in memory, so a restart loses
  them. The close caption is the new `button.close` label (Close / Закрити / Закрыть), in the
  bot-wide language. Past Telegram's 48-hour limit, closing removes only the close button. The bean
  is `@ConditionalOnMissingBean`.
- **The close tap is handled before conversations.** A callback with the reserved data
  `sessionbot:close` deletes its message without folding into the chat's conversation, so an open
  command goes on; it runs no `AuthInterceptor`, guard or handler. `TelegramUpdateHandler` has a
  constructor that takes the `EphemeralTimers` last.
- **`CommandContext.getOpeningCallbackMessage()`.** The message whose inline button opened the
  context, so a command edits its card even after a tap on a parameter prompt, where
  `getCallbackMessage()` is the prompt the library deletes. A default method; empty for a typed command.
- **`TelegramHtml.escape`.** Escapes `&`, `<` and `>` in text interpolated into an HTML parse-mode
  message, and only those: Telegram decodes no other named entity, so one a general HTML escaper
  emits shows as literal text.
  `null` becomes `""`. It was internal (`…internal.TelegramHtml`, where `null` stayed `null`).
- **A context without a token starts.** Without `sessionbot.telegram.token` and `bot-username` the bot
  still does not start, but `MessageExecutor`, `MessageSender`, `EphemeralMessages`,
  `OutboundMessageBus`, `CommandMenuService` and `FileDownloader` exist in an offline form that sends
  nothing, so a test no longer mocks them; a warning at startup says the bot is offline. An
  application's own beans win, as before.
- **Choices.** A parameter's options can come from an `OptionsProvider` bean computed for the
  conversation (`@Rendering(optionsProvider = ...)`), or from its enum type (the value as Jackson writes
  it, the label `toString()`), besides `@Rendering(options = ...)`. With `@Rendering(onlyOptions = true)`
  an answer that is not one of the options' values — typed, tapped or carried by the command — is
  dropped with the answers after it and the parameter asked again with the new `param.notAnOption`
  label. A provider that fails reaches the command error handlers. Both `options` and `optionsProvider`,
  `onlyOptions` with no options, or a provider type with no bean fail startup.
- **Every button tap is answered.** Telegram shows a spinner on a pressed button until the bot answers
  the callback query; the starter now answers each tap once it has been handled — close taps, guard
  denials and failures included — or after `sessionbot.telegram.callback-answer-timeout` (default 3 s)
  if that takes longer. A command that returns its own `AnswerCallbackQuery` for the tap (a toast or an
  alert) before the timeout is not answered again; one that comes after it is not sent, since the tap was
  answered already. `TelegramUpdateHandler` has a constructor that takes the `CallbackAnswers` last.
- **`@ConditionalOnSessionBot`.** Applies when the bot starts (`sessionbot.telegram.token` and
  `bot-username` set, not blank, not `false`); the auto-configurations use it, and application code that
  runs only with the bot can too.

### Changed

- **Enum parameters are offered their constants** as buttons, and an answer that does not convert to a
  constant is asked again instead of failing the command; any answer that converts is still accepted.
- **Option buttons wrap**, three to a row, instead of sharing one row.
- **The starter's sending beans exist without a token.** `MessageExecutor`, `MessageSender`,
  `EphemeralMessages`, `OutboundMessageBus`, `CommandMenuService` and `FileDownloader` used to be absent
  without `sessionbot.telegram.token` and `bot-username`; they are now offline beans (see Added). Code
  that took a missing bean (`ObjectProvider.getIfAvailable() == null`, `@ConditionalOnBean`) to mean
  that the bot is off should use `@ConditionalOnSessionBot` instead.
- **A blank token or bot username keeps the bot offline.** An empty `sessionbot.telegram.token` (e.g.
  `${SESSIONBOT_TELEGRAM_TOKEN:}` without the variable) used to start the bot, which then long-polled
  Telegram with an empty token in an error loop; blank values now count as not set, like `false`. A
  bot that ran with an empty `bot-username` (it worked in private chats) now stays offline: set it.
- **A refreshed command cleans up after itself.** A button built with `CommandBuilder.refreshContext()`
  forgot the prompts and typed answers that came before it, so they were never deleted and stayed in
  the chat after the command closed; they are now deleted with the rest.
- **Date and time prompts are sent as HTML**, so a parameter name with `&`, `<` or `>` reads right
  instead of showing its entities. Their labels are HTML now, as the text prompts' already were: an
  override of `date.formatHint` escapes `<` and `&`.
- **A command may return what `MessageSender` emits.** A value a command method returns that is not a
  Telegram method (the `Message` of `send`, a `Boolean`, a list) is skipped and logged at `DEBUG`; the
  methods around it are executed in order and the command completes and cleans up as usual. It used
  to fail the command with a `ClassCastException` after the message had been sent.

## 0.2.0 — 2026-12-01

### Added

- **`PhotoHandler`.** A bean of this interface receives a bare photo (`supports(List<PhotoSize>)`,
  `handle(CommandContext, List<PhotoSize>)`), like `DocumentHandler`; bare updates are now routed
  contact, document, photo, then text. `UpdateWrapper` gains `getPhotos()`, `getCaption()` and
  `getMediaGroupId()`. `TelegramUpdateHandler`'s constructors take a `List<PhotoHandler>` after the
  text handlers; a photo with no matching handler still falls back to `/help`.
- **`FileDownloader`.** `download(fileId, maxBytes)` reads a document's or photo's file into memory and
  fails with `FileTooLargeException` over the cap. Telegram answers `getFile` only after copying the
  file, which can take longer than the message client's 10-second read timeout. The default
  implementation therefore has an OkHttp client of its own, which waits `sessionbot.telegram.file-timeout`
  (`15s`) per attempt and keeps an idle connection for one minute. A `getFile` left unanswered is tried
  once more on a new connection. A call that times out is logged, saying whether its connection was
  new or reused. The bean is `@ConditionalOnMissingBean`.
- **`ReplyHandler`.** A bean of this interface claims a bare text the bot was waiting for:
  `claim(CommandContext, String)` returns a `Mono<Reply>`, empty to pass the text on, or a `Reply`
  (`Reply.of(…)`, `Reply.silent()`) to take it. Bare updates are now routed contact, document, photo,
  `ReplyHandler` beans in order, then text. `TelegramUpdateHandler` has a constructor that takes a
  `List<ReplyHandler>` after the bot username. With at least one `ReplyHandler` bean, the
  `AuthInterceptor` runs on every bare text before the first `claim`, so an unauthorized sender's text
  ends in the auth refusal and not in `/help`; a bot with none behaves as before.
- **`TextRouter`.** A bean of this interface picks the command a bare text means, once no
  `ReplyHandler` claimed it and no `TextHandler` supports it: `route(CommandContext, String,
  List<CommandOption>)` returns a `Mono<TextRoute>` (a command id and an optional argument). The
  command then runs as if typed `/command argument`, through the `AuthInterceptor`, its guards and
  its parameter prompts, and the sender's next message answers a prompt it sends. `options` are the
  visible commands the sender's guards permit. Only the first bean is asked, after a `typing` chat
  action. An empty result, an error or an unknown command shows `/help`. `TelegramUpdateHandler` has
  a constructor that takes a `List<TextRouter>` after the reply handlers, and `UpdateWrapper` gains
  `typed(Update, String)`. A bot with no `TextRouter` bean behaves as before.

## 0.1.0 — 2026-09-28

First public release.

### Breaking changes and migration

- **Coordinates and packages.** The artifact is `sessionbot-telegram-spring-boot-starter`
  (`com.github.baevkir` on JitPack, `io.github.baevkir` on Maven Central), and every package moved
  from `com.kb.sessionbot` to `io.github.baevkir.sessionbot`:

  | Types | Package |
  |---|---|
  | `CommandContext`, `UpdateWrapper`, `DynamicParameters`, `CommandBuilder`, `AuthInterceptor`, `MessageExecutor`, `OutboundMessageBus`, `InboundUpdateBus`, `ChatUpdateStream` | `io.github.baevkir.sessionbot` |
  | `@BotCommand`, `@CommandMethod`, `@Parameter`, `@Rendering`, `@RenderingOption` | `…sessionbot.annotation` |
  | `@Guarded`, `CommandGuard`, `GuardContext`, `GuardDeniedHandler` | `…sessionbot.guard` |
  | `TextHandler`, `DocumentHandler`, `ContactHandler` | `…sessionbot.handler` |
  | `ParameterRenderer`, `ParameterRequest`, `ParameterOption`, built-in renderers | `…sessionbot.render` |
  | `ErrorHandler`, `BotCommandException`, `BotAuthException`, default error handlers | `…sessionbot.error` |
  | `LocaleProvider`, `ConfiguredLocaleProvider`, `BotLabels` | `…sessionbot.i18n` |
  | `CommandMenuService` | `…sessionbot.menu` |
  | `SessionBotAutoConfiguration`, `SessionBotProperties` | `…sessionbot.autoconfigure` |

  Everything else is in `…sessionbot.internal` and carries no compatibility guarantee.
- **Renamed:** `CommandsSessionBotConfiguration` → `SessionBotAutoConfiguration` and
  `CommandsSessionBotProperties` → `SessionBotProperties` — matters if an app excludes
  auto-configuration by class name (`@SpringBootApplication(exclude = ...)`,
  `spring.autoconfigure.exclude`).
- **Startup now fails fast** on two `@BotCommand` beans sharing an identifier, or one named `help`
  (it clashes with the built-in `/help`).
- **`@Parameter` is allowed on method parameters only** (`@Target(ElementType.PARAMETER)`); it was
  never meant to apply anywhere else.
- **Typed text is no longer split on `&`/`#`.** A typed command's `?`-answers keep today's grammar,
  but `#` inside them is now literal text, not a control-parameter separator — a behavior change, not
  only a fix (see Fixed below).
- **Old skip buttons stop skipping.** Inline keyboards sent before the upgrade with `scipAnswer`
  callback data no longer skip once the bot is upgraded — the wire key is now `skip`. Keyboards
  carrying `approved` or `initiator` still decode (those keys are unchanged); only the dedicated
  accessors were removed (see Removed below) — read them with `hasParam("approved")` /
  `getParam("initiator")`.
- **`CommandContext` is read-only.** `getChatId()`, `getCommandUpdate()` and `getCurrentUpdate()`
  work as before; `getUser()` and `getCallbackMessage()` are new — replace hand-written helpers that
  derive the tapped message from `getCurrentUpdate()`/`getCommandUpdate()` with
  `getCallbackMessage()`. Mutators, `getState()`, `getUpdates()`, `getQuestionMessages()` and
  `getInitialUpdate()` are gone. In tests replace `CommandContext.create(…)`/`forUpdate(…)` with
  `CommandContext.of(update)`.
- **`permit-commands` defaults to empty.** Add `sessionbot.telegram.permit-commands: [start]` if
  `/start` must run before the `AuthInterceptor` recognizes the caller.
- **`LocaleProvider.getLocale(User)`** replaces `getLocale(String userName)`;
  `BotLabels.resolve(text, User)` replaces `resolve(text, String)`.
- **Renamed:** `CommandBuilder.scipAnswer` → `skipAnswer`, `DynamicParameters.canScipAnswer` →
  `canSkipAnswer` (wire key `skip`), `ParameterRendererFactory` → `CompositeParameterRenderer`,
  `Option` → `ParameterOption(value, label)`.
- **Removed:** `CommandBuilder.commandApproved()`/`setInitiator()` and
  `DynamicParameters.commandApproved()`/`getInitiator()` — use `addParam`/`getParam`;
  `BotMethodPresenter`/`AbstractMessagePresenter`; overriding the `HelpCommand` or `CommandsFactory`
  beans.
- **Tests** that mock `CommandsSessionBot` can drop the mock when the token is empty (the bot does
  not start), or import it from `…sessionbot.internal`. Tests touching `MethodMatcher`,
  `MessageDescriptor` or `GuardResolver` now depend on internals.
- **Fewer transitive dependencies.** The library no longer brings Guava, commons-collections4 or
  Lombok onto your classpath (Lombok is `provided`), and it no longer pins commons-lang3 (it still
  arrives, newer, through `telegrambots-meta`). A bot that used any of these without declaring it
  must add it to its own pom.

### Added

- Released under the MIT License.
- Group chats: `/cmd@ThisBot` runs, `/cmd@OtherBot` is ignored (see README for the current
  limitation).
- `TextHandler.supports(text)` — several text handlers can split the work.
- `CommandContext.getUser()`, `getCallbackMessage()`, `CommandContext.of(update)`.

### Fixed

- Typed text can no longer forge answers or control parameters; `CommandBuilder` escapes reserved
  characters.
- Commands wrapped in AOP proxies (`@Transactional`, …) are dispatched, with their advice.
- Error replies never show exception messages; error handlers match exception subclasses.
- `/help` releases the chat at once; bare updates no longer accumulate in one context.
- An update with no resolvable chat no longer terminates the inbound stream.
- HTML in command descriptions and prompts is escaped.
- The jar now ships `spring-configuration-metadata.json`, so IDEs complete and document the
  `sessionbot.telegram.*` properties.

### Known limitations

- If a bare-update handler fails, the error reply is sent and the chat's stream ends there, so
  further updates already queued for that chat in the same burst are dropped (see README, "Bare
  updates").
- A guarded multi-step command is not safe in a group chat yet: the conversation belongs to the chat,
  not the member, so any member can continue one opened by another under the opener's permissions
  (see README, "Group chats").
