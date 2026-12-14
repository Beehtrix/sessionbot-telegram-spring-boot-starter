package io.github.baevkir.sessionbot.render;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import io.github.baevkir.sessionbot.internal.TappedMessages;
import org.reactivestreams.Publisher;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;

import static java.time.format.DateTimeFormatter.ISO_DATE;
import static org.springframework.util.CollectionUtils.isEmpty;

public class DateParameterRenderer implements ParameterRenderer {
    private static final String DATE_PROPERTY = "date-renderer-date";
    private static final String CONTINUE_CHOOSE = "date-renderer-continue";

    private final BotLabels labels;
    private final Clock clock;
    private final boolean quickAnswers;

    public DateParameterRenderer(BotLabels labels) {
        this(labels, Clock.systemDefaultZone(), true);
    }

    /** A calendar whose today is the clock's; with {@code quickAnswers} it starts with today and the next two days. */
    public DateParameterRenderer(BotLabels labels, Clock clock, boolean quickAnswers) {
        this.labels = labels;
        this.clock = clock;
        this.quickAnswers = quickAnswers;
    }

    @Override
    public Publisher<? extends PartialBotApiMethod<?>> render(ParameterRequest parameterRequest) {
        return Mono.fromSupplier(() -> {
            var today = LocalDate.now(clock);
            var date = Optional.ofNullable(parameterRequest.getContext().getDynamicParams().getParam(DATE_PROPERTY))
                .map(LocalDate::parse)
                .orElse(today)
                .withDayOfMonth(1);

            var calendar = parameterRequest.getContext().getCurrentUpdate().flatMap(TappedMessages::refOf);
            if (parameterRequest.getContext().getDynamicParams().hasParam(CONTINUE_CHOOSE) && calendar.isPresent()) {
                return calendar.get().editKeyboard(buildKeyBoard(parameterRequest, date, today));
            }
            return SendMessage
                .builder()
                .chatId(parameterRequest.getContext().getChatId())
                .text(labels.dateFormatHint(parameterRequest.getContext(), parameterRequest.getText(), today.format(ISO_DATE)))
                .parseMode(ParseMode.HTML)
                .replyMarkup(buildKeyBoard(parameterRequest, date, today))
                .build();
        });
    }

    private InlineKeyboardMarkup buildKeyBoard(ParameterRequest parameterRequest, LocalDate date, LocalDate today) {
        List<InlineKeyboardRow> rowsInline = new ArrayList<>(answerRows(parameterRequest, today));

        rowsInline.add(new InlineKeyboardRow(
            InlineKeyboardButton.builder()
                .text(labels.month(parameterRequest.getContext(), date.getMonth()) + " " + date.getYear())
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build()
        ));

        rowsInline.add(new InlineKeyboardRow(
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.MONDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build(),
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.TUESDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build(),
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.WEDNESDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build(),
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.THURSDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build(),
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.FRIDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build(),
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.SATURDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build(),
            InlineKeyboardButton.builder()
                .text(labels.weekday(parameterRequest.getContext(), DayOfWeek.SUNDAY))
                .callbackData(CommandBuilder.create().addParam(DATE_PROPERTY, date.format(ISO_DATE)).addParam(CONTINUE_CHOOSE).build())
                .build()
        ));

        var currentDate = date.withDayOfMonth(1);
        var currentMonth = currentDate.getMonthValue();

        for (int weekIndex = 1; weekIndex <= 6; weekIndex++) {
            if (currentDate.getMonthValue() != currentMonth) {
                break;
            }
            InlineKeyboardRow weekRow = new InlineKeyboardRow();
            for (int dayIndex = 1; dayIndex <= 7; dayIndex++) {
                if (currentDate.getDayOfWeek().getValue() > dayIndex || currentDate.getMonthValue() != currentMonth) {
                    weekRow.add(
                        InlineKeyboardButton.builder()
                            .text(" ")
                            .callbackData(CommandBuilder.create()
                                .addParam(DATE_PROPERTY, date.format(ISO_DATE))
                                .addParam(CONTINUE_CHOOSE)
                                .build())
                            .build()
                    );
                    continue;
                }
                var dayOfMonth = currentDate.getDayOfMonth();
                var isCurrentDate = currentDate.isEqual(today);
                weekRow.add(
                    InlineKeyboardButton.builder()
                        .text((isCurrentDate ? "<" : "") + dayOfMonth + (isCurrentDate ? ">" : ""))
                        .callbackData(CommandBuilder.create().addAnswer(currentDate.format(ISO_DATE)).build())
                        .build()
                );
                currentDate = currentDate.plusDays(1);
            }
            rowsInline.add(weekRow);
        }

        rowsInline.add(new InlineKeyboardRow(
                InlineKeyboardButton.builder()
                    .text("<")
                    .callbackData(
                        CommandBuilder.create()
                            .addParam(DATE_PROPERTY, date.minusMonths(1).format(ISO_DATE))
                            .addParam(CONTINUE_CHOOSE)
                            .build()
                    )
                    .build(),
                InlineKeyboardButton.builder()
                    .text(">")
                    .callbackData(
                        CommandBuilder.create()
                            .addParam(DATE_PROPERTY, date.plusMonths(1).format(ISO_DATE))
                            .addParam(CONTINUE_CHOOSE)
                            .build()
                    )
                    .build()
            )
        );

        if (!parameterRequest.isRequired()) {
            rowsInline.add(
                new InlineKeyboardRow(InlineKeyboardButton.builder()
                    .text(labels.skip(parameterRequest.getContext()))
                    .callbackData(CommandBuilder.create().skipAnswer(parameterRequest.getIndex()).build())
                    .build())
            );
        }
        return InlineKeyboardMarkup.builder()
            .keyboard(rowsInline)
            .build();
    }

    /** The parameter's options, else the quick row, above the calendar. */
    private List<InlineKeyboardRow> answerRows(ParameterRequest parameterRequest, LocalDate today) {
        var context = parameterRequest.getContext();
        if (!isEmpty(parameterRequest.getOptions())) {
            return OptionRows.of(parameterRequest.getOptions(), labels, context);
        }
        if (!quickAnswers) {
            return List.of();
        }
        return List.of(new InlineKeyboardRow(
            dayButton(labels.today(context), today),
            dayButton(labels.tomorrow(context), today.plusDays(1)),
            dayButton(labels.dayAfterTomorrow(context), today.plusDays(2))));
    }

    private static InlineKeyboardButton dayButton(String text, LocalDate day) {
        return InlineKeyboardButton.builder()
            .text(text)
            .callbackData(CommandBuilder.create().addAnswer(day.format(ISO_DATE)).build())
            .build();
    }
}
