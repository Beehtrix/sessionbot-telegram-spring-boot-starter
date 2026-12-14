package io.github.baevkir.sessionbot.render;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.internal.ConversationState;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import io.github.baevkir.sessionbot.CommandContext;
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
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class TimeParameterRendererTest {

    private static final Clock NOON_UTC = Clock.fixed(Instant.parse("2026-12-13T12:07:00Z"), ZoneOffset.UTC);
    private static final BotLabels UKRAINIAN = Fixtures.labels(Locale.forLanguageTag("uk"));

    /** The hour grid alone, as the tests of the grid see it. */
    private final TimeParameterRenderer renderer = new TimeParameterRenderer(UKRAINIAN, NOON_UTC, false);
    private final TimeParameterRenderer quickRenderer = new TimeParameterRenderer(UKRAINIAN, NOON_UTC, true);

    private static ConversationState commandContext() {
        return Fixtures.contextFor("/order");
    }

    private static ConversationState tapped(String callbackData) {
        return commandContext().addUpdate(Fixtures.answerWrapper(2, 555, callbackData));
    }

    private static ParameterRequest request(CommandContext context, boolean required) {
        return request(context, required, null);
    }

    private static ParameterRequest request(CommandContext context, boolean required, List<ParameterOption> options) {
        return ParameterRequest.builder()
            .context(context)
            .index(0)
            .text("Час")
            .parameterType(LocalTime.class)
            .required(required)
            .options(options)
            .build();
    }

    @Test
    void firstRenderSendsTheHourGrid() {
        StepVerifier.create(Mono.from(renderer.render(request(commandContext(), true))))
            .assertNext(method -> {
                assertThat(method).isInstanceOf(SendMessage.class);
                var rows = ((InlineKeyboardMarkup) ((SendMessage) method).getReplyMarkup()).getKeyboard();
                assertThat(rows).hasSize(4);
                assertThat(rows).allSatisfy(row -> assertThat(row).hasSize(6));
                assertThat(rows.getFirst().getFirst().getText()).isEqualTo("00");
                assertThat(rows.getLast().getLast().getText()).isEqualTo("23");
                assertThat(rows.get(3).get(1).getText()).isEqualTo("19");
                assertThat(rows.get(3).get(1).getCallbackData())
                    .contains("time-renderer-hour:19")
                    .contains("time-renderer-continue");
            })
            .verifyComplete();
    }

    @Test
    void tappingAnHourEditsTheSameMessageIntoItsQuarterHours() {
        var context = tapped("#time-renderer-hour:19&time-renderer-continue");

        StepVerifier.create(Mono.from(renderer.render(request(context, true))))
            .assertNext(method -> {
                assertThat(method).isInstanceOf(EditMessageReplyMarkup.class);
                var edit = (EditMessageReplyMarkup) method;
                assertThat(edit.getMessageId()).isEqualTo(555);
                var rows = edit.getReplyMarkup().getKeyboard();
                assertThat(rows.getFirst()).extracting(InlineKeyboardButton::getText)
                    .containsExactly("19:00", "19:15", "19:30", "19:45");
                assertThat(rows.getFirst().get(2).getCallbackData()).isEqualTo("19:30");
                assertThat(rows.get(1).getFirst().getText()).isEqualTo("Назад");
                assertThat(rows).hasSize(2);
            })
            .verifyComplete();
    }

    @Test
    void choosingTheHourOnAnEphemeralClockEditsItAsEphemeral() {
        var context = ConversationState.forCommand(Fixtures.wrap(
                Fixtures.groupEphemeralCommandUpdate(1, 7001, Fixtures.alice(), "/order")))
            .addUpdate(Fixtures.wrap(Fixtures.groupEphemeralTapUpdate(2, 900, Fixtures.alice(),
                "#time-renderer-hour:19&time-renderer-continue")));

        StepVerifier.create(Mono.from(renderer.render(request(context, true))))
            .assertNext(method -> assertThat(method)
                .isInstanceOfSatisfying(EditEphemeralMessageReplyMarkup.class, edit -> {
                    assertThat(edit.getEphemeralMessageId()).isEqualTo(900);
                    assertThat(edit.getReceiverUserId()).isEqualTo(7L);
                }))
            .verifyComplete();
    }

    @Test
    void backReturnsToTheHourGridInPlace() {
        var context = tapped("#time-renderer-continue");

        StepVerifier.create(Mono.from(renderer.render(request(context, true))))
            .assertNext(method -> {
                assertThat(method).isInstanceOf(EditMessageReplyMarkup.class);
                assertThat(((EditMessageReplyMarkup) method).getReplyMarkup().getKeyboard()).hasSize(4);
            })
            .verifyComplete();
    }

    @Test
    void anOptionalTimeGetsASkipRow() {
        StepVerifier.create(Mono.from(renderer.render(request(commandContext(), false))))
            .assertNext(method -> {
                var rows = ((InlineKeyboardMarkup) ((SendMessage) method).getReplyMarkup()).getKeyboard();
                assertThat(rows).hasSize(5);
                assertThat(rows.getLast()).extracting(InlineKeyboardButton::getText).containsExactly("Пропустити");
            })
            .verifyComplete();
    }

    @Test
    void theFactoryRoutesLocalTimeToTheTimeRenderer() {
        ParameterRenderer wrongRenderer = request -> Mono.error(new AssertionError("wrong renderer"));
        var factory = new CompositeParameterRenderer(wrongRenderer, wrongRenderer, wrongRenderer, renderer);

        StepVerifier.create(Mono.from(factory.render(request(commandContext(), true))))
            .assertNext(method -> assertThat(method).isInstanceOf(SendMessage.class))
            .verifyComplete();
    }

    @Test
    void thePromptIsSentAsHtml() {
        var request = ParameterRequest.builder()
            .context(commandContext()).index(0).text("Q&amp;A").parameterType(LocalTime.class).required(true).build();

        StepVerifier.create(Mono.from(renderer.render(request)))
            .assertNext(method -> {
                var prompt = (SendMessage) method;
                assertThat(prompt.getParseMode()).isEqualTo(ParseMode.HTML);
                assertThat(prompt.getText()).contains("Q&amp;A");
            })
            .verifyComplete();
    }

    @Test
    void theQuickRowAnswersNowAndTheFixedHours() {
        var rows = rows(quickRenderer, request(commandContext(), true));

        assertThat(texts(rows.getFirst())).containsExactly("Зараз", "09:00", "12:00", "18:00");
        assertThat(rows.getFirst()).extracting(InlineKeyboardButton::getCallbackData)
            .containsExactly(answer("12:07"), answer("09:00"), answer("12:00"), answer("18:00"));
        assertThat(rows.get(1).getFirst().getText()).isEqualTo("00");
    }

    @Test
    void theZoneDecidesNow() {
        var inKyiv = new TimeParameterRenderer(UKRAINIAN, NOON_UTC.withZone(ZoneId.of("Europe/Kyiv")), true);

        var rows = rows(inKyiv, request(commandContext(), true));

        assertThat(rows.getFirst().getFirst().getCallbackData()).isEqualTo(answer("14:07"));
    }

    @Test
    void theMinuteStepHasNoQuickRow() {
        var rows = rows(quickRenderer, request(tapped("#time-renderer-hour:19&time-renderer-continue"), true));

        assertThat(allTexts(rows)).doesNotContain("Зараз");
        assertThat(texts(rows.getFirst())).containsExactly("19:00", "19:15", "19:30", "19:45");
    }

    @Test
    void aParametersOptionsReplaceTheQuickRow() {
        var rows = rows(quickRenderer, request(commandContext(), true, List.of(new ParameterOption("08:30", "08:30"))));

        assertThat(texts(rows.getFirst())).containsExactly("08:30");
        assertThat(rows.getFirst().getFirst().getCallbackData()).isEqualTo(answer("08:30"));
        assertThat(allTexts(rows)).doesNotContain("Зараз");
    }

    @Test
    void anOptionLabelIsShownInTheViewersLanguage() {
        var rows = rows(quickRenderer, request(commandContext(), true, List.of(new ParameterOption("12:07", "{time.now}"))));

        assertThat(rows.getFirst().getFirst().getText()).isEqualTo("Зараз");
    }

    @Test
    void withoutQuickAnswersTheHourGridComesFirst() {
        var gridOnly = new TimeParameterRenderer(UKRAINIAN, NOON_UTC, false);

        var rows = rows(gridOnly, request(commandContext(), true));

        assertThat(rows.getFirst().getFirst().getText()).isEqualTo("00");
    }

    @Test
    void aParametersOptionsShowWithoutQuickAnswers() {
        var rows = rows(renderer, request(commandContext(), true, List.of(new ParameterOption("08:30", "08:30"))));

        assertThat(texts(rows.getFirst())).containsExactly("08:30");
        assertThat(rows.get(1).getFirst().getText()).isEqualTo("00");
    }

    @Test
    void anOptionalTimeKeepsItsSkipRowLast() {
        var rows = rows(quickRenderer, request(commandContext(), false));

        assertThat(texts(rows.getFirst())).containsExactly("Зараз", "09:00", "12:00", "18:00");
        assertThat(texts(rows.getLast())).containsExactly("Пропустити");
    }

    @Test
    void theLabelsOnlyConstructorShowsQuickAnswers() {
        var rows = rows(new TimeParameterRenderer(UKRAINIAN), request(commandContext(), true));

        assertThat(rows.getFirst().getFirst().getText()).isEqualTo("Зараз");
    }

    /** The keyboard of a prompt, or of the edit that moves between its steps. */
    private static List<InlineKeyboardRow> rows(ParameterRenderer renderer, ParameterRequest request) {
        PartialBotApiMethod<?> method = Mono.from(renderer.render(request)).block();
        ReplyKeyboard markup = switch (method) {
            case SendMessage send -> send.getReplyMarkup();
            case EditMessageReplyMarkup edit -> edit.getReplyMarkup();
            default -> throw new AssertionError("not a clock: " + method);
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
