package io.github.baevkir.sessionbot.render;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.internal.ConversationState;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboard;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class DateParameterRendererTest {
    private static final Clock EVENING_IN_KYIV = Clock.fixed(Instant.parse("2026-12-13T19:00:00Z"), ZoneId.of("Europe/Kyiv"));
    private static final Clock PAST_MIDNIGHT_IN_KYIV = Clock.fixed(Instant.parse("2026-11-30T22:30:00Z"), ZoneId.of("Europe/Kyiv"));
    private static final Locale UKRAINIAN = Locale.forLanguageTag("uk");
    private static final ParameterOption CHRISTMAS = new ParameterOption("2026-12-25", "Christmas");

    @Test
    void theMonthHeaderUsesTheBotLanguage() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.forLanguageTag("uk")));
        var context = Fixtures.contextFor("/order").addUpdate(Fixtures.answerWrapper(2, 555, "#date-renderer-date:2026-09-01"));
        var request = ParameterRequest.builder()
            .context(context).index(0).text("Дата").parameterType(LocalDate.class).required(true).build();

        StepVerifier.create(Mono.from(renderer.render(request)))
            .assertNext(method -> {
                var rows = ((InlineKeyboardMarkup) ((SendMessage) method).getReplyMarkup()).getKeyboard();
                assertThat(rows.get(1).getFirst().getText()).isEqualTo("Вересень 2026");
            })
            .verifyComplete();
    }

    @Test
    void turningThePageOfAnEphemeralCalendarEditsItAsEphemeral() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH));
        var context = ConversationState.forCommand(Fixtures.wrap(
                Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/order?schedule")))
            .addUpdate(Fixtures.wrap(Fixtures.groupEphemeralTapUpdate(2, 900, Fixtures.alice(),
                "#date-renderer-date:2026-09-01&date-renderer-continue")));
        var request = ParameterRequest.builder()
            .context(context).index(0).text("Date").parameterType(LocalDate.class).required(true).build();

        StepVerifier.create(Mono.from(renderer.render(request)))
            .assertNext(method -> assertThat(method)
                .isInstanceOfSatisfying(EditEphemeralMessageReplyMarkup.class, edit -> {
                    assertThat(edit.getEphemeralMessageId()).isEqualTo(900);
                    assertThat(edit.getReceiverUserId()).isEqualTo(7L);
                }))
            .verifyComplete();
    }

    @Test
    void thePromptIsSentAsHtml() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH));
        var request = ParameterRequest.builder()
            .context(Fixtures.contextFor("/order")).index(0).text("Q&amp;A").parameterType(LocalDate.class).required(true).build();

        StepVerifier.create(Mono.from(renderer.render(request)))
            .assertNext(method -> {
                var prompt = (SendMessage) method;
                assertThat(prompt.getParseMode()).isEqualTo(ParseMode.HTML);
                assertThat(prompt.getText()).contains("Q&amp;A");
            })
            .verifyComplete();
    }

    @Test
    void theQuickRowAnswersTodayTomorrowAndTheDayAfter() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), EVENING_IN_KYIV, true);

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).build());

        assertThat(texts(rows.getFirst())).containsExactly("Today", "Tomorrow", "In 2 days");
        assertThat(rows.getFirst()).extracting(InlineKeyboardButton::getCallbackData)
            .containsExactly(answer("2026-12-13"), answer("2026-12-14"), answer("2026-12-15"));
        assertThat(rows.get(1).getFirst().getText()).isEqualTo("December 2026");
    }

    @Test
    void theQuickRowIsInTheViewersLanguage() {
        var renderer = new DateParameterRenderer(Fixtures.labels(UKRAINIAN), EVENING_IN_KYIV, true);

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).build());

        assertThat(texts(rows.getFirst())).containsExactly("Сьогодні", "Завтра", "Післязавтра");
    }

    @Test
    void aPagedCalendarKeepsTodaysQuickRow() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), EVENING_IN_KYIV, true);
        var context = Fixtures.contextFor("/order")
            .addUpdate(Fixtures.answerWrapper(2, 555, "#date-renderer-date:2027-03-01&date-renderer-continue"));

        var method = Mono.from(renderer.render(request(context).build())).block();

        assertThat(method).isInstanceOf(EditMessageReplyMarkup.class);
        var rows = rows(method);
        assertThat(rows.getFirst()).extracting(InlineKeyboardButton::getCallbackData)
            .containsExactly(answer("2026-12-13"), answer("2026-12-14"), answer("2026-12-15"));
        assertThat(rows.get(1).getFirst().getText()).isEqualTo("March 2027");
    }

    @Test
    void theZoneDecidesWhichDayIsToday() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), PAST_MIDNIGHT_IN_KYIV, true);

        var prompt = (SendMessage) Mono.from(renderer.render(request(Fixtures.contextFor("/order")).build())).block();

        var rows = rows(prompt);
        assertThat(rows.getFirst()).extracting(InlineKeyboardButton::getCallbackData)
            .containsExactly(answer("2026-12-01"), answer("2026-12-02"), answer("2026-12-03"));
        assertThat(rows.get(1).getFirst().getText()).isEqualTo("December 2026");
        assertThat(allTexts(rows)).contains("<1>");
        assertThat(prompt.getText()).contains("2026-12-01");
    }

    @Test
    void aParametersOptionsReplaceTheQuickRow() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), EVENING_IN_KYIV, true);

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).options(List.of(CHRISTMAS)).build());

        assertThat(texts(rows.getFirst())).containsExactly("Christmas");
        assertThat(rows.getFirst().getFirst().getCallbackData()).isEqualTo(answer("2026-12-25"));
        assertThat(allTexts(rows))
            .doesNotContain("Today");
    }

    @Test
    void anOptionLabelIsShownInTheViewersLanguage() {
        var renderer = new DateParameterRenderer(Fixtures.labels(UKRAINIAN), EVENING_IN_KYIV, true);
        var tomorrow = new ParameterOption("2026-12-14", "{date.tomorrow}");

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).options(List.of(tomorrow)).build());

        assertThat(rows.getFirst().getFirst().getText()).isEqualTo("Завтра");
    }

    @Test
    void withoutQuickAnswersTheCalendarComesFirst() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), EVENING_IN_KYIV, false);

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).build());

        assertThat(rows.getFirst().getFirst().getText()).isEqualTo("December 2026");
    }

    @Test
    void aParametersOptionsShowWithoutQuickAnswers() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), EVENING_IN_KYIV, false);

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).options(List.of(CHRISTMAS)).build());

        assertThat(texts(rows.getFirst())).containsExactly("Christmas");
        assertThat(rows.get(1).getFirst().getText()).isEqualTo("December 2026");
    }

    @Test
    void anOptionalDateKeepsItsSkipRowLast() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH), EVENING_IN_KYIV, true);

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).required(false).build());

        assertThat(texts(rows.getFirst())).containsExactly("Today", "Tomorrow", "In 2 days");
        assertThat(texts(rows.getLast())).containsExactly("Skip");
    }

    @Test
    void theLabelsOnlyConstructorShowsQuickAnswers() {
        var renderer = new DateParameterRenderer(Fixtures.labels(Locale.ENGLISH));

        var rows = rows(renderer, request(Fixtures.contextFor("/order")).build());

        assertThat(rows.getFirst().getFirst().getText()).isEqualTo("Today");
    }

    private static ParameterRequest.ParameterRequestBuilder request(CommandContext context) {
        return ParameterRequest.builder()
            .context(context).index(0).text("Date").parameterType(LocalDate.class).required(true);
    }

    private static List<InlineKeyboardRow> rows(ParameterRenderer renderer, ParameterRequest request) {
        return rows(Mono.from(renderer.render(request)).block());
    }

    /** The keyboard of a prompt, or of the edit that turns its page. */
    private static List<InlineKeyboardRow> rows(PartialBotApiMethod<?> method) {
        ReplyKeyboard markup = switch (method) {
            case SendMessage send -> send.getReplyMarkup();
            case EditMessageReplyMarkup edit -> edit.getReplyMarkup();
            default -> throw new AssertionError("not a calendar: " + method);
        };
        return ((InlineKeyboardMarkup) markup).getKeyboard();
    }

    private static List<String> texts(InlineKeyboardRow row) {
        return row.stream().map(InlineKeyboardButton::getText).toList();
    }

    private static List<String> allTexts(List<InlineKeyboardRow> rows) {
        return rows.stream().flatMap(List::stream).map(InlineKeyboardButton::getText).toList();
    }

    private static String answer(String value) {
        return CommandBuilder.create().addAnswer(value).build();
    }
}
