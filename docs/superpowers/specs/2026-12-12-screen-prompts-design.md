# Parameter renderers that return a Screen

Date: 2026-12-12 · Status: approved by the owner · Milestone 0.10.0 · Issue #140

## Intent

A `ParameterRenderer` returns Telegram methods, so a custom prompt is built by hand, while commands, `@OnCallback`
methods and `ScreenSender` already speak `Screen` and `Response`. This step lets a renderer return a `Response`,
rendered and run as a command's is, so an app writes its prompts in the same terms as the rest of its screens.

Above all it lets a prompt be the command's own card: the conversation's card turns into a field's prompt (a
calendar, the options), and once the answer comes the command shows its result on the same card. That card is not
deleted when the conversation ends, as the prompts sent as new messages are. A conversation opened by a typed command
gets its card from its first prompt shown on a card, so "one card" works however the command was started. This is the third of the five
steps toward forms (#142), whose "one card" layout needs it; #141 (quick answers) and #142 build on it.

## What a person sees

```
Task card: "Buy milk · due —"   [Due date]
tap [Due date]   → the command asks `due`; its renderer shows a calendar on the same card
tap a day        → the answer goes to `due`; the command shows the task card again on that card
                   nothing is deleted: the card is the command's, not a prompt sent for the question
```

```
types /task 7    → the command asks `due`; its renderer shows the calendar "on the card": there is none, so a new
                   message is sent, and it becomes the conversation's card
tap a day        → the command shows the task card on that message, which stays in the chat
```

A prompt a screen renderer sends as a new message behaves exactly as a prompt does today: it is answered by a tap or
a reply, changed through (#139), and deleted when the conversation ends.

## What a bot writes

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

@CommandMethod(arguments = "due&{task}&{due}")
public Mono<Response> due(@Parameter("task") Long task,
                          @Parameter(value = "due", rendering = @Rendering(name = "dueRenderer")) LocalDate due) {
    return tasks.setDue(task, due).map(saved -> Response.onCard(cards.task(saved)));
}
```

## Behaviour

**The interface.** A new public interface in package `render`, beside `ParameterRenderer`:

```java
@FunctionalInterface
public interface ScreenParameterRenderer {
    Mono<Response> render(ParameterRequest request);
}
```

It takes the same `ParameterRequest` (its text is HTML-escaped, so `Text.trusted(request.getText())` shows it).
`ParameterRenderer` does not change.

**Choosing it.** A parameter picks a screen renderer as it picks any renderer: `@Rendering(name = "...")` names a bean
of either interface, `@Rendering(type = ...)` a class of either interface. `Rendering.type` widens from
`Class<? extends ParameterRenderer>` to `Class<?>` (source-compatible for every `type = X.class` written today). A
`type` that implements neither interface fails startup, naming the command and the method, in the checks that run when
a `CommandsDispatcher` is built, offline too. The bean itself is still looked up when the prompt is rendered, as
today. No class can implement both interfaces, since both declare `render(ParameterRequest)` with incompatible
return types, so an app migrates a renderer by replacing it. The default renderer (`defaultParameterRenderer`, `CompositeParameterRenderer`)
and every built-in renderer stay `ParameterRenderer`s: the "options … not supported" prompt and the built-ins look the
default up as one, so an app's `defaultParameterRenderer` bean that is not a `ParameterRenderer` fails startup when the
bot's beans are resolved; a parameter that wants a screen names its renderer *(builder-check call)*.

**Running the response.** The prompt's `Response` runs as a command's does, through `ResponseExecutor`: every screen is
rendered first (a rendering failure is the command's error, as for a command's result), the toast answers the tap
through the command's claim, and the steps run in order, a refused step logged and the rest run. Every step kind is
allowed, as for a command. The same happens when a rejected answer is asked again, since that goes through the same
renderer.

**Which messages are prompts.** Every message a step of the prompt's response shows (a send, a send to the acting
member, a screen shown on the card, an edit of a message) is recorded as a prompt of the parameter the step asks (the
`AskedParameter` of #139), so a tap on it or a reply to it answers that parameter, and in a group it routes as any
prompt of its member does (taps by another member get `conversation.notYours`). For "the latest prompt" (#139) the
rules of today hold *(builder-check call)*: a message that becomes a prompt (the card's first prompt, too) is the
latest, and so is a prompt shown again for another parameter (the card asking the next field); a prompt shown again
for the same parameter (paging a calendar) keeps its place.

**The conversation's card** (owner's choice: the card moves). A conversation has a card: at first the message it was
opened from, when it was opened by a tap; none when it was opened by a typed command. When an `onCard` step of a
prompt's response has to send a new message (there is no card, the card is gone, or it cannot show the screen, a text
prompt on a photo card say, and is replaced as `onCard` replaces a command's card), that message becomes the
conversation's card. Every later step that shows on "the card" uses it: a later prompt's `onCard`, and the command's
own `Response.onCard`, `showOnCard`, `deleteCard` and the `ScreenSender` calls on the card of this conversation. Only a
prompt's `onCard` moves the card: a command's own result never does, so a bot without screen renderers behaves as
today. `CommandContext.getOpeningCallbackMessage()` keeps meaning the message the conversation was opened from. A
refresh keeps the card.

**What is deleted at the end.** A prompt the response sent as a new message is deleted however the conversation ends,
as today, unless it is the conversation's card. The conversation's card is never deleted at the end, nor is any other
message a prompt showed by editing it: neither with the prompts nor as a tapped message of the conversation, in a
private chat or a group. A card that was replaced was deleted by the replace, as a command's card is. After the end a
kept message is no prompt any more: its taps route as any message's do.

**Groups and private conversations.** A text screen a prompt sends as a new message is made a group prompt as a text
prompt is (`GroupChats.asGroupPrompt`: a selective `ForceReply` when it has no keyboard, replying to the member's
latest message); in a private conversation it goes only to the member, as `Response.send` already does, and gets the
`ForceReply` a private text prompt gets. A screen of another kind (a photo, a document) is sent as it is: a member
answers it with a reply.

**Nothing else changes.** A `ParameterRenderer`'s prompt runs as today. The "options … not supported" prompt uses the
default renderer, as today. Offline, nothing is sent, as for any response.

## Compatibility

Nothing changes for an existing bot: every renderer it has is a `ParameterRenderer`, nothing about those changes, and
only a screen prompt moves the conversation's card.
`Rendering.type` accepts more; code that reads `rendering().type()` as `Class<? extends ParameterRenderer>` (not the
library's users, as far as anyone knows) would need a cast. The CHANGELOG lists the new interface under Added and the
widened `Rendering.type` under Changed.

## Approaches

1. **A new interface beside `ParameterRenderer`** (chosen by the owner). Nothing breaks, the type is strict, and a
   reader sees at once that the renderer returns a screen. It costs a second interface for one idea; the default
   renderer stays on Telegram methods until #141 / #142 decide otherwise.
2. **Widen `ParameterRenderer.render` to `Publisher<?>`.** One interface, and implementations still compile, but code
   that calls a renderer and expects Telegram methods (a renderer delegating to `defaultParameterRenderer`) stops
   compiling, against "an existing bot upgrades without code changes".
3. **A default `prompt` method on `ParameterRenderer`** that the library calls instead of `render`. One interface,
   nothing breaks, but a screen renderer must still implement a `render` nobody calls.

## Goals, non-goals, anti-goals

Goals: a renderer returns a `Response`; its messages are prompts in every sense a prompt is (matched, routed, asked
again, deleted at the end); a prompt can be the command's card, and that card survives the end.

Non-goals: turning the built-in renderers into screen renderers (#141, #142); forms (#142); handlers returning screens
(#135); helpers for answer and skip buttons (a prompt builds them with `CommandBuilder`, as today).

Anti-goals: any change for a bot that does not use the new interface; a screen prompt that is only half a prompt
(sent but never deleted, or shown but not matched to its parameter); the library deleting a card the app owns.

## Left to the builder

How `ResponseExecutor` reports the messages a prompt's steps show and whether each was sent or edited (a callback, a
variant of `execute`, or the steps' results); how `ConversationState` records a kept prompt beside the deleted ones
(today `questionMessages` holds sent `Message`s, and an ephemeral send yields only a `MessageRef`) and holds the
conversation's card; how `MessageScreenSender` and `ResponseExecutor` resolve "the card" against it, in a private
conversation too; where the startup check of `Rendering.type` lives; the names of internal methods.
