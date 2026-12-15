package io.github.baevkir.sessionbot.render;

import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** A parameter's options as keyboard rows, three to a row, each labelled in the viewer's language. */
final class OptionRows {
    private static final int OPTIONS_PER_ROW = 3;

    private OptionRows() {
    }

    static List<InlineKeyboardRow> of(List<ParameterOption> options, BotLabels labels, CommandContext context) {
        List<InlineKeyboardRow> rows = new ArrayList<>();
        for (int i = 0; i < options.size(); i += OPTIONS_PER_ROW) {
            rows.add(options.subList(i, Math.min(i + OPTIONS_PER_ROW, options.size())).stream()
                .map(option -> InlineKeyboardButton.builder()
                    .text(labels.resolve(option.label(), context))
                    .callbackData(CommandBuilder.create().addAnswer(option.value()).build())
                    .build())
                .collect(Collectors.toCollection(InlineKeyboardRow::new)));
        }
        return rows;
    }
}
