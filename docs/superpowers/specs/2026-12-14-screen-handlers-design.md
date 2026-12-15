# Screens everywhere a bot sends: a bounded ScreenSender, handlers that return screens, actions checked offline (#134, #135, #136)

Date: 2026-12-14 · Status: approved by the owner · Milestone 0.10.0

## Intent

An app that moves to screens still has three places where it has to go back to Telegram methods, or where a mistake
passes its tests:

- a send that an HTTP request waits on needs a bound, and only `MessageSender` has one (#134);
- a text, photo, document or contact handler returns Telegram methods, while a command may return a `Screen` or a
  `Response` (#135);
- a button whose action no `@OnCallback` method takes renders fine offline, so it passes every test and fails in
  production (#136).

All three were found while moving family-iot's bots to screens (family-iot #192); its shopping and workout bots wait
for them.

## What a bot writes

```java
// #134: a screen shown while an API request waits, bounded like MessageSender.withTimeout
screens.withTimeout(Duration.ofSeconds(10)).send(chatId, card, viewer);

// #135: a handler returns a screen, or a response, as a command does
@Override
public Publisher<?> handle(CommandContext context, String text) {
    return captures.capture(context, text).map(card -> Response.send(card));
}
```

#136 needs no code: an offline context's screens fail on an unhandled action as online ones do.

## Behaviour

### #134 `ScreenSender.withTimeout(Duration)`

- A default method on `ScreenSender`, so an app's own sender still compiles. The default bounds each method's whole
  `Mono`, since the library cannot see the Telegram calls inside a sender it did not write.
- The library's `MessageScreenSender` overrides it: the same sender over `messageSender.withTimeout(timeout)`, so
  each Telegram call it makes is bounded separately (an edit and the send it falls back to). It keeps its own
  shaping of sends (a prompt's sender stays a prompt's).
- A call with no answer in time fails with a plain `TelegramCallException` with no error code, logged once at WARN,
  and may still have landed, as `MessageSender.withTimeout` says. A timed-out edit does not fall back to a send.
- A zero or negative timeout fails with `IllegalArgumentException`, as `MessageSender.withTimeout` does.
- Offline, the sender returns itself, since the offline `MessageSender` already does.

### #135 Handlers return a `Screen` or a `Response`

- `TextHandler.handle`, `PhotoHandler.handle`, `DocumentHandler.handle`, `ContactHandler.handle`,
  `UpdateHandler.handle` and `BotMembershipHandler.changed` return `Publisher<?>` instead of
  `Publisher<? extends PartialBotApiMethod<?>>`.
- Their elements are resolved as a command's results are (`InvocationResultResolver`), one by one and in order: a
  Telegram method is executed as it is, a `Screen` runs as `Response.onCard(screen)`, a `Response` is carried out
  by the `ResponseExecutor`, and anything else is skipped with a DEBUG line.
- A handler's context has no card to edit, so `onCard` sends a new message; the exception is an `UpdateHandler` on a tap
  on an inline message, whose card is that message, so it is edited.
- A failure keeps today's handling of each handler: an error on a message becomes a command error; an
  `UpdateHandler`'s or `BotMembershipHandler`'s error on any other update is logged and dropped. A null result fails
  like any other handler error.
- `ReplyHandler` (`Reply.of(methods)`) and `TextRouter` are unchanged.

### #136 The offline renderer checks actions

- Offline, `ScreenRenderer` asks `CommandChecks` whether an `@OnCallback` method takes the action, as the online
  renderer asks the command registry. A button whose action has no handler fails with the same
  `IllegalArgumentException("No @OnCallback method handles …")`.
- `CommandChecks` keeps the registry it builds at startup, instead of dropping it, and answers from it. Before it
  has run, no action is handled, as online before `HandlerMethods` has run.

## Goals, non-goals, anti-goals

- Goal: an app can show every message of a screen-based bot as a screen, and its tests catch an unhandled action.
- Non-goal: changing `ReplyHandler`, `TextRouter` or `ParameterRenderer`.
- Non-goal: a bare `Screen` (not in a `Publisher`) as a handler's result.
- Anti-goal: breaking an existing handler, at compile time or at run time.

## Compatibility

- #134 and #135 change no existing behaviour. The handler methods' erasure stays `Publisher`, so a handler compiled
  against 0.9.0 links, and an override that returns `Flux<SendMessage>` or `Mono<PartialBotApiMethod<?>>` still
  compiles. Code that calls a handler through its interface and needs its elements typed as Telegram methods no
  longer compiles; it casts or calls the implementing class.
- #136 is a behaviour change for tests: an offline context that renders a button whose action has no handler in that
  context now fails. Goes under "Changed" in the CHANGELOG, with what to do: register the handler in that context or
  stop rendering the button.

## Approaches

- #135 return type: `Publisher<?>` (chosen by the owner) against `Object`. `Object` would allow `return screen` as a
  command does, but loses the type and changes the erasure, so a handler compiled against 0.9.0 would fail to link.
  A handler wraps a single screen in `Mono.just`.
- #134 bound: per Telegram call in the library's sender (chosen), against one bound around each whole method. Per
  call matches `MessageSender.withTimeout`, which the screen sender is built on; the whole-method bound is only the
  default for a sender the library cannot look into.
- #135 scope: the four handlers the issue names, plus `UpdateHandler` and `BotMembershipHandler` (my call), since
  they share the dispatch path and the API reads the same across all handlers.

## Left to the builder

- How `TelegramUpdateHandler` reaches the `ResponseExecutor` (a constructor argument from the auto-configuration is
  the expected way; its older public constructors may fail a `Screen` or `Response` element with a clear error).
- The class name of the default timed screen sender.
- Three pull requests, in the order #134, #136, #135, each with its tests and its README, CHANGELOG and CLAUDE.md
  lines.
