package io.github.baevkir.sessionbot.render;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.internal.TappedMessages;
import org.reactivestreams.Publisher;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.util.CollectionUtils.isEmpty;

/**
 * Renders a {@code LocalTime} parameter as buttons: an hour grid first, then that hour's quarter hours.
 * Moving between the two steps rides dynamic parameters and edits the same message, the way
 * {@link DateParameterRenderer} pages months; a minute button answers {@code HH:mm}.
 */
public class TimeParameterRenderer implements ParameterRenderer {

    private static final String HOUR_PROPERTY = "time-renderer-hour";
    private static final String CONTINUE_CHOOSE = "time-renderer-continue";
    private static final int HOURS_PER_ROW = 6;
    private static final List<Integer> MINUTES = List.of(0, 15, 30, 45);
    private static final List<String> QUICK_TIMES = List.of("09:00", "12:00", "18:00");

    private final BotLabels labels;
    private final Clock clock;
    private final boolean quickAnswers;

    public TimeParameterRenderer(BotLabels labels) {
        this(labels, Clock.systemDefaultZone(), true);
    }

    /** A time picker whose now is the clock's; with {@code quickAnswers} its hour grid starts with now and three fixed times. */
    public TimeParameterRenderer(BotLabels labels, Clock clock, boolean quickAnswers) {
        this.labels = labels;
        this.clock = clock;
        this.quickAnswers = quickAnswers;
    }

    @Override
    public Publisher<? extends PartialBotApiMethod<?>> render(ParameterRequest parameterRequest) {
        return Mono.fromSupplier(() -> {
            var context = parameterRequest.getContext();
            var dynamicParams = context.getDynamicParams();
            var keyboard = dynamicParams.hasParam(HOUR_PROPERTY)
                ? minuteKeyboard(parameterRequest, Integer.parseInt(dynamicParams.getParam(HOUR_PROPERTY)))
                : hourKeyboard(parameterRequest);
            var tapped = context.getCurrentUpdate().flatMap(TappedMessages::refOf);
            if (dynamicParams.hasParam(CONTINUE_CHOOSE) && tapped.isPresent()) {
                return tapped.get().editKeyboard(keyboard);
            }
            return SendMessage.builder()
                .chatId(context.getChatId())
                .text(parameterRequest.getText())
                .parseMode(ParseMode.HTML)
                .replyMarkup(keyboard)
                .build();
        });
    }

    private InlineKeyboardMarkup hourKeyboard(ParameterRequest parameterRequest) {
        List<InlineKeyboardRow> rows = new ArrayList<>(answerRows(parameterRequest));
        var row = new InlineKeyboardRow();
        for (int hour = 0; hour < 24; hour++) {
            row.add(InlineKeyboardButton.builder()
                .text(String.format("%02d", hour))
                .callbackData(CommandBuilder.create()
                    .addParam(HOUR_PROPERTY, String.valueOf(hour))
                    .addParam(CONTINUE_CHOOSE)
                    .build())
                .build());
            if (row.size() == HOURS_PER_ROW) {
                rows.add(row);
                row = new InlineKeyboardRow();
            }
        }
        addSkipRow(rows, parameterRequest);
        return InlineKeyboardMarkup.builder().keyboard(rows).build();
    }

    /** The parameter's options, else the quick row, above the hour grid. */
    private List<InlineKeyboardRow> answerRows(ParameterRequest parameterRequest) {
        var context = parameterRequest.getContext();
        if (!isEmpty(parameterRequest.getOptions())) {
            return OptionRows.of(parameterRequest.getOptions(), labels, context);
        }
        if (!quickAnswers) {
            return List.of();
        }
        var now = LocalTime.now(clock);
        var row = new InlineKeyboardRow(timeButton(labels.now(context), String.format("%02d:%02d", now.getHour(), now.getMinute())));
        QUICK_TIMES.forEach(time -> row.add(timeButton(time, time)));
        return List.of(row);
    }

    private static InlineKeyboardButton timeButton(String text, String time) {
        return InlineKeyboardButton.builder()
            .text(text)
            .callbackData(CommandBuilder.create().addAnswer(time).build())
            .build();
    }

    private InlineKeyboardMarkup minuteKeyboard(ParameterRequest parameterRequest, int hour) {
        List<InlineKeyboardRow> rows = new ArrayList<>();
        var minuteRow = new InlineKeyboardRow();
        for (int minute : MINUTES) {
            var time = String.format("%02d:%02d", hour, minute);
            minuteRow.add(InlineKeyboardButton.builder()
                .text(time)
                .callbackData(CommandBuilder.create().addAnswer(time).build())
                .build());
        }
        rows.add(minuteRow);
        rows.add(new InlineKeyboardRow(InlineKeyboardButton.builder()
            .text(labels.back(parameterRequest.getContext()))
            .callbackData(CommandBuilder.create().addParam(CONTINUE_CHOOSE).build())
            .build()));
        addSkipRow(rows, parameterRequest);
        return InlineKeyboardMarkup.builder().keyboard(rows).build();
    }

    private void addSkipRow(List<InlineKeyboardRow> rows, ParameterRequest parameterRequest) {
        if (!parameterRequest.isRequired()) {
            rows.add(new InlineKeyboardRow(InlineKeyboardButton.builder()
                .text(labels.skip(parameterRequest.getContext()))
                .callbackData(CommandBuilder.create().skipAnswer(parameterRequest.getIndex()).build())
                .build()));
        }
    }
}
