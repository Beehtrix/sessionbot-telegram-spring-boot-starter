# Quick Answers in the Date and Time Prompts Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A row of one-tap answers above the date calendar (Today, Tomorrow, the day after) and the time's hour grid (Now, 09:00, 12:00, 18:00), on by default, replaced by a parameter's own options.

**Architecture:** `DateParameterRenderer` and `TimeParameterRenderer` put the row at the top of the keyboard they already build, from a `Clock` in the configured zone. A parameter's options replace the default row; the option rows the text prompt already builds move into a shared package-private helper. Two properties in `SessionBotProperties` reach the renderers through the auto-configured beans.

**Tech Stack:** Java 25, Spring Boot 4.1, telegrambots 10, Reactor, JUnit 5, AssertJ, reactor-test.

**Spec:** `docs/superpowers/specs/2026-12-13-quick-answers-design.md`

## Global Constraints

- `sessionbot.telegram.time-zone`: a `ZoneId`, default `ZoneId.systemDefault()`.
- `sessionbot.telegram.quick-answers`: a `boolean`, default `true`; `false` turns off only the default buttons, never a parameter's options.
- Date row: Today, Tomorrow, the day after tomorrow, answering ISO dates (`yyyy-MM-dd`) as a calendar day does.
- Time row: Now (the current `HH:mm`, unrounded), `09:00`, `12:00`, `18:00`; on the hour grid only, never on the minute step.
- A parameter's options (`ParameterRequest.getOptions()`) replace the default row, three to a row, labels resolved as `TextParameterRenderer` resolves them.
- Label keys in `sessionbot-labels.properties`, `_uk`, `_ru`: `date.today`, `date.tomorrow`, `date.dayAfterTomorrow`, `time.now`.
- `DateParameterRenderer(BotLabels)` and `TimeParameterRenderer(BotLabels)` stay, meaning `Clock.systemDefaultZone()` and quick answers on.
- The build fails on any compiler warning; only current telegrambots API.
- No one-letter identifiers (a classic `for` index excepted); members public-first, private helpers after, nested types last; short javadoc.
- Commits: plain prose bodies, no AI attribution; `git add` every new file; never stage `target/`, `.idea/`, `.DS_Store`.

## Review Focus

- An optional date or time: the quick row is first and the Skip row stays last.
- A calendar paged to another month: its quick row still answers today, not a day of the page's month.
- An unknown `sessionbot.telegram.time-zone` (`Mars/Base`) fails startup naming the property, rather than falling back silently.
- An option whose label is a `{key}` label is shown in the viewer's language in the date and time prompts, as in the text prompt.

---

### Task 1: Quick answers in the date prompt, and the two properties

**Files:**
- Create: `src/main/java/io/github/baevkir/sessionbot/render/OptionRows.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/render/TextParameterRenderer.java` (its option loop, lines 38-47)
- Modify: `src/main/java/io/github/baevkir/sessionbot/render/DateParameterRenderer.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/i18n/BotLabels.java` (typed accessors, beside `skip`)
- Modify: `src/main/resources/sessionbot-labels.properties`, `sessionbot-labels_uk.properties`, `sessionbot-labels_ru.properties`
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotProperties.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfiguration.java:283-287` (`dateParameterRenderer`)
- Test: `src/test/java/io/github/baevkir/sessionbot/render/DateParameterRendererTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/i18n/BotLabelsTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfigurationTest.java`, `SessionBotPropertiesTest.java`

**Interfaces:**
- Produces: `OptionRows.of(List<ParameterOption> options, BotLabels labels, CommandContext context) → List<InlineKeyboardRow>` (package-private `final class` in `render`, rows of up to 3, each button answering its option's value via `CommandBuilder.create().addAnswer(value).build()`, its label through `labels.resolve(label, context)`).
- Produces: `BotLabels.today(CommandContext)`, `tomorrow(CommandContext)`, `dayAfterTomorrow(CommandContext)`, `now(CommandContext)` → `String`.
- Produces: `SessionBotProperties.getTimeZone() → ZoneId`, `isQuickAnswers() → boolean`.
- Produces: `public DateParameterRenderer(BotLabels labels, Clock clock, boolean quickAnswers)`.

- [ ] **Step 1: Write the failing tests**

In `DateParameterRendererTest`, a fixed clock and a helper:

```java
private static final Clock EVENING_IN_KYIV = Clock.fixed(Instant.parse("2026-12-13T19:00:00Z"), ZoneId.of("Europe/Kyiv"));
private static final Clock PAST_MIDNIGHT_IN_KYIV = Clock.fixed(Instant.parse("2026-12-13T22:30:00Z"), ZoneId.of("Europe/Kyiv"));

private static List<InlineKeyboardRow> rows(PartialBotApiMethod<?> method)  // the keyboard of a SendMessage or of an edit
```

Tests (English labels unless named):

```java
@Test void theQuickRowAnswersTodayTomorrowAndTheDayAfter()
// new DateParameterRenderer(labels(ENGLISH), EVENING_IN_KYIV, true), required request
// rows.getFirst() texts == ["Today", "Tomorrow", "In 2 days"]
// rows.getFirst() callback data == CommandBuilder.create().addAnswer("2026-12-13").build(), "…2026-12-14…", "…2026-12-15…"
// rows.get(1).getFirst().getText() == "December 2026"

@Test void theQuickRowIsInTheViewersLanguage()
// uk labels: rows.getFirst() texts == ["Сьогодні", "Завтра", "Післязавтра"]

@Test void aPagedCalendarKeepsTodaysQuickRow()
// context tapped "#date-renderer-date:2027-03-01&date-renderer-continue" (as turningThePage… does), EVENING_IN_KYIV
// the edit's rows.getFirst() answers 2026-12-13, 2026-12-14, 2026-12-15; rows.get(1) header "March 2027"

@Test void theZoneDecidesWhichDayIsToday()
// PAST_MIDNIGHT_IN_KYIV (22:30 UTC on the 13th is 00:30 on the 14th in Kyiv)
// quick row answers 2026-12-14, 2026-12-15, 2026-12-16; a day button reads "<14>"; the prompt text contains "2026-12-14"

@Test void aParametersOptionsReplaceTheQuickRow()
// options [new ParameterOption("2026-12-25", "Christmas")]; rows.getFirst() == one button "Christmas" answering 2026-12-25;
// no button in the keyboard reads "Today"

@Test void anOptionLabelIsShownInTheViewersLanguage()
// uk labels, options [new ParameterOption("2026-12-14", "{date.tomorrow}")] → rows.getFirst().getFirst().getText() == "Завтра"

@Test void withoutQuickAnswersTheCalendarComesFirst()
// new DateParameterRenderer(labels, EVENING_IN_KYIV, false): rows.getFirst().getFirst().getText() == "December 2026"

@Test void aParametersOptionsShowWithoutQuickAnswers()
// quickAnswers false, the Christmas option: rows.getFirst() is the Christmas button

@Test void anOptionalDateKeepsItsSkipRowLast()
// required(false): rows.getFirst() is the quick row, rows.getLast() texts == ["Skip"]

@Test void theLabelsOnlyConstructorShowsQuickAnswers()
// new DateParameterRenderer(labels(ENGLISH)): rows.getFirst().getFirst().getText() == "Today"
```

The existing `theMonthHeaderUsesTheBotLanguage` reads the header at `rows.get(1)` now.

In `BotLabelsTest`:

```java
@Test void quickAnswersAreTranslated()
// en: today "Today", tomorrow "Tomorrow", dayAfterTomorrow "In 2 days", now "Now"
// uk: "Сьогодні", "Завтра", "Післязавтра", "Зараз"
// ru: "Сегодня", "Завтра", "Послезавтра", "Сейчас"
```

In `SessionBotAutoConfigurationTest`:

```java
@Test void timeZoneAndQuickAnswersBind()
// activeRunner defaults: getTimeZone() == ZoneId.systemDefault(), isQuickAnswers() == true
// with "sessionbot.telegram.time-zone=Europe/Kyiv", "sessionbot.telegram.quick-answers=false": ZoneId.of("Europe/Kyiv"), false

@Test void anUnknownTimeZoneFailsStartup()
// "sessionbot.telegram.time-zone=Mars/Base": context hasFailed(), failure messages contain "sessionbot.telegram.time-zone"

@Test void theQuickAnswersSwitchReachesTheDateRenderer()
// "sessionbot.telegram.quick-answers=false": the "dateParameterRenderer" bean renders a request whose
// rows.getFirst().getFirst().getText() is a month header (not "Today")
```

`SessionBotPropertiesTest.configurationMetadataIsGeneratedForEveryProperty` also expects `"sessionbot.telegram.time-zone"` and `"sessionbot.telegram.quick-answers"`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -q test -Dtest='DateParameterRendererTest,BotLabelsTest,SessionBotAutoConfigurationTest,SessionBotPropertiesTest'`
Expected: compilation fails on the three-argument constructor, `BotLabels.today` and `SessionBotProperties.getTimeZone`. Add those signatures with bodies that change nothing (the constructor ignoring its new arguments, accessors returning `""`, the properties' fields) and run again: the new tests fail on their assertions, the existing ones pass.

- [ ] **Step 3: Implement**

- `OptionRows.of(...)`: the loop `TextParameterRenderer` has today, moved; `TextParameterRenderer` calls it (its tests guard the move).
- Labels, en / uk / ru: `date.today=Today|Сьогодні|Сегодня`, `date.tomorrow=Tomorrow|Завтра|Завтра`, `date.dayAfterTomorrow=In 2 days|Післязавтра|Послезавтра`, `time.now=Now|Зараз|Сейчас`; accessors beside `skip`.
- `SessionBotProperties`: `timeZone` (`ZoneId`, default `ZoneId.systemDefault()`, javadoc "The zone the date and time prompts read today and now in.") and `quickAnswers` (`boolean`, default `true`, javadoc "Whether the date and time prompts offer their quick answers; a parameter's own options show either way."), after `language`.
- `DateParameterRenderer`: fields `clock` and `quickAnswers`; the labels-only constructor delegates with `Clock.systemDefaultZone(), true`. Every `LocalDate.now()` becomes `LocalDate.now(clock)` (the first month, the hint, the today marker). `buildKeyBoard` starts with `OptionRows.of(options, …)` when the request has options, else, with `quickAnswers`, one row of today, today + 1, today + 2 answering their ISO dates.
- `SessionBotAutoConfiguration.dateParameterRenderer(BotLabels botLabels, SessionBotProperties properties)` → `new DateParameterRenderer(botLabels, Clock.system(properties.getTimeZone()), properties.isQuickAnswers())`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -q test -Dtest='DateParameterRendererTest,TextParameterRendererTest,BotLabelsTest,SessionBotAutoConfigurationTest,SessionBotPropertiesTest'`
Expected: PASS.

- [ ] **Step 5: Run the suite and commit**

Run: `mvn -B test`
Expected: `Tests run: …, Failures: 0, Errors: 0`, BUILD SUCCESS.

```bash
git add src/main/java/io/github/baevkir/sessionbot/render/OptionRows.java
git add -u
git commit -m "feat: quick answers in the date prompt, in the bot's time zone (#141)"
```

### Task 2: Quick answers in the time prompt, and the docs

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/render/TimeParameterRenderer.java`
- Modify: `src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfiguration.java:289-293` (`timeParameterRenderer`)
- Test: `src/test/java/io/github/baevkir/sessionbot/render/TimeParameterRendererTest.java`
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfigurationTest.java`
- Docs: `README.md` (a "### Dates and times" section before "### Parameter records", and two rows in "Configuration reference"), `CHANGELOG.md` (0.10.0), `CLAUDE.md` ("Parameter renderers")

**Interfaces:**
- Consumes: `OptionRows.of(...)`, `BotLabels.now(CommandContext)`, `SessionBotProperties.getTimeZone()` / `isQuickAnswers()` from Task 1.
- Produces: `public TimeParameterRenderer(BotLabels labels, Clock clock, boolean quickAnswers)`.

- [ ] **Step 1: Write the failing tests**

In `TimeParameterRendererTest` (uk labels, as the class has them):

```java
private static final Clock NOON_UTC = Clock.fixed(Instant.parse("2026-12-13T12:07:00Z"), ZoneOffset.UTC);

@Test void theQuickRowAnswersNowAndTheFixedHours()
// new TimeParameterRenderer(labels(uk), NOON_UTC, true): rows.getFirst() texts == ["Зараз", "09:00", "12:00", "18:00"],
// callback data == addAnswer("12:07"), addAnswer("09:00"), addAnswer("12:00"), addAnswer("18:00")
// rows.get(1).getFirst().getText() == "00"

@Test void theZoneDecidesNow()
// the same instant in Europe/Kyiv: the first button answers "14:07"

@Test void theMinuteStepHasNoQuickRow()
// tapped "#time-renderer-hour:19&time-renderer-continue": no button reads "Зараз"; rows.getFirst() texts == ["19:00", "19:15", "19:30", "19:45"]

@Test void aParametersOptionsReplaceTheQuickRow()
// options [new ParameterOption("08:30", "08:30")]: rows.getFirst() == one button "08:30" answering "08:30"; no "Зараз"

@Test void anOptionLabelIsShownInTheViewersLanguage()
// options [new ParameterOption("12:07", "{time.now}")]: rows.getFirst().getFirst().getText() == "Зараз"

@Test void withoutQuickAnswersTheHourGridComesFirst()
// quickAnswers false: rows.getFirst().getFirst().getText() == "00"

@Test void anOptionalTimeKeepsItsSkipRowLast()
// required(false), quick answers on: rows.getFirst() is the quick row, rows.getLast() texts == ["Пропустити"]

@Test void theLabelsOnlyConstructorShowsQuickAnswers()
// new TimeParameterRenderer(labels(uk)): rows.getFirst().getFirst().getText() == "Зараз"
```

The existing grid tests (`firstRenderSendsTheHourGrid`, `anOptionalTimeGetsASkipRow`) test the grid alone: their renderer is built with `NOON_UTC, false`.

In `SessionBotAutoConfigurationTest`:

```java
@Test void theQuickAnswersSwitchReachesTheTimeRenderer()
// "sessionbot.telegram.quick-answers=false": the "timeParameterRenderer" bean's rows.getFirst().getFirst().getText() == "00"
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -q test -Dtest='TimeParameterRendererTest,SessionBotAutoConfigurationTest'`
Expected: compilation fails on the three-argument constructor; with a constructor that ignores its new arguments, the new tests fail on their assertions.

- [ ] **Step 3: Implement**

- `TimeParameterRenderer`: fields `clock`, `quickAnswers`; the labels-only constructor delegates with `Clock.systemDefaultZone(), true`; a constant `QUICK_TIMES = List.of("09:00", "12:00", "18:00")`. `hourKeyboard` starts with `OptionRows.of(options, …)` when the request has options, else, with `quickAnswers`, one row: `labels.now(context)` answering `LocalTime.now(clock)` as `%02d:%02d`, then the three fixed times. `minuteKeyboard` is unchanged.
- `SessionBotAutoConfiguration.timeParameterRenderer(BotLabels botLabels, SessionBotProperties properties)` as for the date.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -q test -Dtest='TimeParameterRendererTest,DateParameterRendererTest,SessionBotAutoConfigurationTest'`
Expected: PASS.

- [ ] **Step 5: Run the suite and commit the time prompt**

Run: `mvn -B test`
Expected: `Tests run: …, Failures: 0, Errors: 0`, BUILD SUCCESS.

```bash
git add -u
git commit -m "feat: quick answers in the time prompt (#141)"
```

- [ ] **Step 6: Write the docs**

- README "### Dates and times": the two rows (a sketch as in the spec), a parameter's options replacing them (`@RenderingOption("08:30")`; an `OptionsProvider` for a relative answer), `quick-answers=false`, `time-zone`, and that a button's value is fixed when the prompt is drawn (Now is the time it was shown; Today tapped after midnight is the day before).
- README "Configuration reference": `sessionbot.telegram.time-zone` (default *the JVM's zone*) and `sessionbot.telegram.quick-answers` (default `true`).
- CHANGELOG 0.10.0, Added: "Quick answers in the date and time prompts (#141)…", the properties. Changed: every date and time prompt shows the quick row after an upgrade (`quick-answers=false` turns it off); a date or time parameter's options now show in its prompt, where they were ignored.
- CLAUDE.md, "Parameter renderers": one sentence on the quick row, `OptionRows`, the `Clock` from `time-zone` and the switch.

- [ ] **Step 7: Verify and commit the docs**

Run: `mvn -B clean verify`
Expected: `Tests run: …, Failures: 0, Errors: 0`, BUILD SUCCESS.

```bash
git add README.md CHANGELOG.md CLAUDE.md
git commit -m "docs: quick answers in the README, CHANGELOG and CLAUDE.md"
```
