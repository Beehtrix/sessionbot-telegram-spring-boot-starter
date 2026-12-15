# Quick answers in the date and time prompts

Date: 2026-12-13 · Status: approved by the owner · Milestone 0.10.0 · Issue #141

## Intent

The date prompt is a calendar only, so the answers people give most, today and tomorrow, take a search through it,
and at the end of a month a page turn. The time prompt takes two taps, an hour and then a quarter. A row of quick
answers above each, one tap each, makes the common answers fast in every bot that asks for a date or a time. #142
(forms) builds on both prompts.

## What a person sees

```
Due date? (Format: 2026-12-13)      What time?
[Today][Tomorrow][Day after]        [Now][09:00][12:00][18:00]
[     December 2026     ]           [00][01][02][03][04][05]
 …the calendar as today…             …the hour grid as today…
```

- **Date:** Today, Tomorrow, the day after tomorrow, in one row above the calendar. A tap answers with the ISO date
  a calendar day sends.
- **Time:** Now, 09:00, 12:00 and 18:00, in one row above the hour grid. Now answers the current `HH:mm`, unrounded.
  The quick row is on the hour grid only: the minute step keeps its Back button.
- The labels are in the viewer's language (en, uk, ru bundles): `date.today`, `date.tomorrow`,
  `date.dayAfterTomorrow`, `time.now`.

## Decided by the owner

- The quick answers: Today, Tomorrow, the day after tomorrow; Now, 09:00, 12:00, 18:00.
- On by default: an upgraded bot shows the row in every date and time prompt without a code change.
  `sessionbot.telegram.quick-answers=false` turns the default buttons off.
- Approach A: the two built-in renderers grow the row themselves.

## Approaches

- **A, picked.** `DateParameterRenderer` and `TimeParameterRenderer` put the row at the top of the keyboard they
  already build, so it stays on every calendar page. Least code, no risk to paging.
- **B.** Rewrite both as `ScreenParameterRenderer`s. Closer to #142's one-card form, but `CompositeParameterRenderer`
  and the "options not supported" prompt take the built-ins as plain renderers, so it is a rewrite of the calendar
  and the clock for one row. Worth it later if #142 needs the calendar inside one card.
- **C.** A wrapper that adds the row to any renderer's keyboard. Generic, but it has to reach into another
  renderer's `SendMessage` and edits; nothing but the date and time needs it.

## The design

- **A parameter's own quick answers.** A date or time parameter's options (`@Rendering(options)`, an
  `OptionsProvider`, as the text prompt shows them) take the place of the default buttons, three to a row as
  `TextParameterRenderer` lays them out: `@RenderingOption("08:30")` for a fixed time, a provider for a relative
  answer such as "in an hour". They show even with `quick-answers=false`, which turns off only the defaults. No new
  API.
- **Time zone.** `sessionbot.telegram.time-zone` (a `ZoneId`, default the JVM's zone) decides what Today, Now, the
  calendar's first month, its today marker and the hint's example date mean. The renderers take a `Clock` in that
  zone. Telegram does not tell a user's zone, so it is one per bot.
- **Constructors.** The current `DateParameterRenderer(BotLabels)` and `TimeParameterRenderer(BotLabels)` stay and
  behave as the default configuration (the JVM's zone, quick answers on); a new constructor takes the `Clock` and
  the switch. The auto-configured beans use the new one; an app's own `dateParameterRenderer` or
  `timeParameterRenderer` bean still replaces them.

## My calls

- **A button's value is fixed when the prompt is drawn.** Callback data is set when the keyboard is built, so Now is
  the time the prompt was shown (or the calendar last paged), and Today tapped after midnight is the day before. A
  value read at tap time would need a marker the dispatcher resolves before converting the answer, which is a bigger
  change than this step; a prompt is answered within moments as a rule. Documented in the README.
- An answer from a quick button goes through the same checks as a calendar day: a parameter with `onlyOptions`
  accepts only its options, as today.
- `quick-answers` and `time-zone` live in `SessionBotProperties` beside `language`.

## Not in this step

- Answers resolved at tap time (see above).
- Quick answers in other prompts (text, boolean).
- A per-user time zone.

## Testing

Renderer tests with a fixed `Clock`: the row's labels and values for the date and the time, the row on a paged
calendar, none on the minute step, a parameter's options replacing the defaults (also with the switch off), the
switch off showing no row, the zone moving Today and Now across midnight. An auto-configuration test binds both
properties. Labels present in all three bundles.
