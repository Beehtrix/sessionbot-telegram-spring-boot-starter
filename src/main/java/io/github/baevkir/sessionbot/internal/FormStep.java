package io.github.baevkir.sessionbot.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.baevkir.sessionbot.CommandBuilder;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.TelegramHtml;
import io.github.baevkir.sessionbot.i18n.BotLabels;
import org.reactivestreams.Publisher;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The messages of a step that asks while its method takes a {@code @Form} record: each field's message kept in step
 * with its answer, a prompt turning into {@code Field: value [Change]}, and the asked form's open fields prompted at
 * once. Built when subscribed, field after field, each with the conversation asking that field, so the update handler
 * records each message for its own field.
 */
final class FormStep {

    private final ParameterOptions parameterOptions;
    private final ObjectMapper mapper;
    private final Supplier<BotLabels> labels;
    private final Prompter prompter;

    FormStep(ParameterOptions parameterOptions, ObjectMapper mapper, Supplier<BotLabels> labels, Prompter prompter) {
        this.parameterOptions = parameterOptions;
        this.mapper = mapper;
        this.labels = labels;
        this.prompter = prompter;
    }

    /** Shows {@code form}: every form field's message in step with its answer, the form's open fields prompted. */
    Flux<PartialBotApiMethod<?>> show(ConversationState conversation, MethodDescriptor method, ParameterRecord form,
                                      Optional<ParameterDescriptor> requested) {
        return Flux.defer(() -> {
            conversation.showsForm(fields(method, List.of(form)).stream().map(Field::asked).toList());
            return Flux.concat(fields(method, method.getForms()).stream()
                .map(field -> Flux.defer(() -> fieldStep(conversation, field, form.components().contains(field.parameter()),
                    requested.filter(asked -> asked == field.parameter()).isPresent())))
                .toList());
        });
    }

    /** Every form field's message in step with its answer, for a step that asks a parameter outside the forms. */
    Flux<PartialBotApiMethod<?>> values(ConversationState conversation, MethodDescriptor method) {
        return Flux.defer(() -> {
            conversation.showsForm(List.of());
            return Flux.concat(fields(method, method.getForms()).stream()
                .map(field -> Flux.defer(() -> fieldStep(conversation, field, false, false)))
                .toList());
        });
    }

    /** Asks {@code field} again with {@code text}, in a new message that replaces the one showing it. */
    Flux<PartialBotApiMethod<?>> reask(ConversationState conversation, MethodDescriptor method,
                                       ParameterDescriptor field, String text) {
        return Flux.defer(() -> showPrompt(conversation, fieldOf(method, field), text));
    }

    /** An answered field shows its value; an open one of the shown form has its prompt up, a forced one anew. */
    private Flux<PartialBotApiMethod<?>> fieldStep(ConversationState conversation, Field field, boolean inShownForm,
                                                   boolean forced) {
        var answer = answerAt(conversation, field.position());
        var message = conversation.shownMessage(field.name());
        var value = message.map(ConversationState::refOf).flatMap(conversation::shownValue);
        if (answer != null) {
            if (message.isEmpty() || value.filter(answer::equals).isPresent()) {
                // answered before any message showed it, or showing this answer already
                return Flux.empty();
            }
            return showValue(conversation, field, answer, message.get(), value.isPresent());
        }
        if (inShownForm && (forced || message.isEmpty() || value.isPresent())) {
            return showPrompt(conversation, field, missingText(field.parameter(), conversation));
        }
        return Flux.empty();
    }

    /**
     * Shows the field's answer: the message is edited into it, but a prompt Telegram does not let the bot edit (a
     * {@code ForceReply} one, which a group's text prompt is) is replaced by a new message.
     */
    private Flux<PartialBotApiMethod<?>> showValue(ConversationState conversation, Field field, String answer,
                                                   Message message, boolean showsValue) {
        var previous = Optional.ofNullable(ConversationState.refOf(message));
        return displayValue(field.parameter(), answer, conversation).flatMapMany(display -> {
            var text = labels.get().formValue(conversation,
                CommandsDispatcher.escapedDisplayName(field.parameter(), conversation, labels.get()), display);
            var keyboard = changeKeyboard(field, conversation);
            conversation.asking(field.asked());
            if (previous.isPresent() && (showsValue || editable(message, conversation))) {
                var ref = previous.get();
                return Flux.<PartialBotApiMethod<?>>just(ref.editText(text, ParseMode.HTML, keyboard))
                    .concatWith(Mono.<PartialBotApiMethod<?>>fromRunnable(() -> conversation.showsValue(ref, answer)));
            }
            var send = SendMessage.builder()
                .chatId(conversation.getChatId())
                .text(text)
                .parseMode(ParseMode.HTML)
                .replyMarkup(keyboard)
                .build();
            return Flux.<PartialBotApiMethod<?>>just(send).concatWith(Flux.defer(() -> {
                var shown = recordedSince(conversation, field, Optional.of(message));
                shown.ifPresent(ref -> conversation.showsValue(ref, answer));
                return superseded(conversation, previous, shown);
            }));
        });
    }

    /** Asks the field through its renderer; a new message deletes the one that showed the field before. */
    private Flux<PartialBotApiMethod<?>> showPrompt(ConversationState conversation, Field field, String text) {
        var before = conversation.shownMessage(field.name());
        var previous = before.map(ConversationState::refOf);
        conversation.asking(field.asked());
        return Flux.<PartialBotApiMethod<?>>from(prompter.prompt(field.parameter(), field.position(), conversation, text))
            .concatWith(Flux.defer(() -> {
                var shown = recordedSince(conversation, field, before);
                shown.ifPresent(conversation::showsPrompt);
                return superseded(conversation, previous, shown);
            }));
    }

    /** The delete of the message that showed a field before another one did; none while the same one shows it. */
    private static Flux<PartialBotApiMethod<?>> superseded(ConversationState conversation, Optional<MessageRef> previous,
                                                           Optional<MessageRef> shown) {
        if (previous.isEmpty() || shown.isEmpty() || previous.equals(shown)) {
            return Flux.empty();
        }
        conversation.markDeleted(previous.get());
        return Flux.fromStream(previous.get().delete().stream());
    }

    /**
     * The answer as the field shows it, HTML-escaped: a skip's dash, Yes or No for a {@code Boolean}, the label of the
     * option it is, else the answer as given.
     */
    private Mono<String> displayValue(ParameterDescriptor field, String answer, ConversationState conversation) {
        var fieldLabels = labels.get();
        if (answer.isEmpty() || CommandConstants.NULL_ANSWER.equals(answer)) {
            return Mono.just(TelegramHtml.escape(fieldLabels.formSkipped(conversation)));
        }
        var type = field.getParameterType();
        if (type == Boolean.class || type == boolean.class) {
            return Mono.fromSupplier(() -> TelegramHtml.escape(Boolean.TRUE.equals(mapper.convertValue(answer, Boolean.class))
                ? fieldLabels.yes(conversation)
                : fieldLabels.no(conversation)));
        }
        return parameterOptions.of(field, conversation)
            .map(options -> options.stream()
                .filter(option -> option.value().equals(answer))
                .findFirst()
                .map(option -> fieldLabels.resolve(option.label(), conversation))
                .orElse(answer))
            .map(TelegramHtml::escape);
    }

    private InlineKeyboardMarkup changeKeyboard(Field field, ConversationState conversation) {
        return InlineKeyboardMarkup.builder()
            .keyboardRow(new InlineKeyboardRow(InlineKeyboardButton.builder()
                .text(labels.get().formChange(conversation))
                .callbackData(CommandBuilder.create().at(field.position()).build())
                .build()))
            .build();
    }

    private String missingText(ParameterDescriptor field, ConversationState conversation) {
        return labels.get().missingParameter(conversation,
            CommandsDispatcher.escapedDisplayName(field, conversation, labels.get()));
    }

    /** Whether Telegram lets the bot edit the field's prompt: a text one, never one sent with a {@code ForceReply}. */
    private static boolean editable(Message message, ConversationState conversation) {
        return message.hasText() && (message.getReplyMarkup() != null || !conversation.inGroup());
    }

    /**
     * The message recorded for the field since {@code before} showed it, sent or edited; empty when Telegram refused
     * the call, so the old message keeps what it shows and a later step tries again.
     */
    private static Optional<MessageRef> recordedSince(ConversationState conversation, Field field,
                                                      Optional<Message> before) {
        return conversation.shownMessage(field.name())
            .filter(message -> before.filter(old -> old == message).isEmpty())
            .map(ConversationState::refOf);
    }

    private static String answerAt(ConversationState conversation, int position) {
        var answers = conversation.getCommittedAnswers();
        return position < answers.size() ? answers.get(position) : null;
    }

    /** The fields of {@code forms} by their position in the method's template. */
    private static List<Field> fields(MethodDescriptor method, Collection<ParameterRecord> forms) {
        return forms.stream()
            .flatMap(form -> form.components().stream())
            .map(component -> new Field(component, method.getPlaceholderIndexes().get(component.getName())))
            .sorted(Comparator.comparingInt(Field::position))
            .toList();
    }

    private static Field fieldOf(MethodDescriptor method, ParameterDescriptor field) {
        return new Field(field, method.getPlaceholderIndexes().get(field.getName()));
    }

    /** Asks a form field through its renderer. */
    @FunctionalInterface
    interface Prompter {
        Publisher<? extends PartialBotApiMethod<?>> prompt(ParameterDescriptor field, int position,
                                                           ConversationState conversation, String text);
    }

    private record Field(ParameterDescriptor parameter, int position) {

        String name() {
            return parameter.getName();
        }

        AskedParameter asked() {
            return new AskedParameter(parameter.getName(), position);
        }
    }
}
