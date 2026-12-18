package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.DynamicParameters;
import io.github.baevkir.sessionbot.MessageRef;
import io.github.baevkir.sessionbot.UpdateWrapper;
import org.springframework.util.Assert;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The library's mutable side of a {@link CommandContext}: one chat's fold state and its
 * open &rarr; progress &rarr; close lifecycle. A chat's updates are folded strictly one at a time, so
 * plain collections suffice.
 */
public final class ConversationState implements CommandContext {

    /** Past any template: an {@code #at} beyond it is dropped before the command's templates are known. */
    private static final int MAX_POSITION = 1024;

    private final UpdateWrapper openingUpdate;
    private final boolean command;
    private final List<UpdateWrapper> updates = new ArrayList<>();
    /** By template position, {@code null} where none is given yet; never ends with {@code null}. */
    private final List<String> answers = new ArrayList<>();
    private final List<Message> questionMessages = new ArrayList<>();
    /** The prompts by the order they were first recorded, an edit in place adding none. */
    private final List<Prompt> prompts = new ArrayList<>();
    /** The prompts a screen prompt edited, but those the conversation sent, and its moved card: never deleted. */
    private final Set<MessageRef> kept = new LinkedHashSet<>();
    /** The message recorded last for each asked parameter, by its name. */
    private final Map<String, Message> shown = new HashMap<>();
    /** The answer each value message of a form shows. */
    private final Map<MessageRef, String> values = new HashMap<>();
    /** The messages a step deleted before the end, which the close does not delete again. */
    private final Set<MessageRef> deleted = new LinkedHashSet<>();
    /** The fields of the form the conversation shows, in template order; empty while it shows none. */
    private List<AskedParameter> formFields = List.of();
    /** The message a screen prompt sent in place of the card; {@code null} while the card is the opening one. */
    private Message card;
    private ContextState state = ContextState.open;
    private boolean pendingAnswersCommitted;
    /** The parameter the current step asks, recorded on each prompt it sends; {@code null} for none. */
    private AskedParameter asking;
    /** The position the current update asks again; {@code null} for none. */
    private Integer requestedPosition;

    private ConversationState(UpdateWrapper openingUpdate, boolean command) {
        this.openingUpdate = openingUpdate;
        this.command = command;
    }

    /** The seed of a chat's fold, before any update arrived. */
    public static ConversationState empty() {
        return new ConversationState(null, false);
    }

    public static ConversationState forCommand(UpdateWrapper commandUpdate) {
        Assert.isTrue(commandUpdate.isCommand(), "Context should be created only for command.");
        var conversation = new ConversationState(commandUpdate, true);
        var position = commandUpdate.getDynamicParams().getAnswerPosition().orElse(0);
        if (position <= MAX_POSITION) {
            put(conversation.answers, position, commandUpdate.getAnswers());
        }
        return conversation;
    }

    /** A context for one update outside any command: plain text, a document, a contact, a stray button tap. */
    public static ConversationState forBareUpdate(UpdateWrapper update) {
        Assert.isTrue(!update.isCommand(), "A command opens a command context");
        var conversation = new ConversationState(update, false);
        conversation.updates.add(update);
        return conversation;
    }

    @Override
    public String getChatId() {
        return openingUpdate == null ? null : openingUpdate.getChatId();
    }

    @Override
    public User getUser() {
        return openingUpdate == null ? null : openingUpdate.getFrom();
    }

    @Override
    public String getCommand() {
        return command ? openingUpdate.getCommand() : null;
    }

    /** The committed answers, with the latest update's at the position it addresses. */
    @Override
    public List<String> getAnswers() {
        var pending = getPendingArguments();
        if (pending.isEmpty()) {
            return getCommittedAnswers();
        }
        var position = pendingPosition();
        if (position > MAX_POSITION) {
            return getCommittedAnswers();
        }
        var result = new ArrayList<>(answers);
        put(result, position, pending);
        return trimmed(result);
    }

    /** The answers without the latest update's, which are not written yet. */
    public List<String> getCommittedAnswers() {
        return trimmed(answers);
    }

    @Override
    public UpdateWrapper getCommandUpdate() {
        return openingUpdate;
    }

    @Override
    public Optional<UpdateWrapper> getCurrentUpdate() {
        return updates.isEmpty() ? Optional.empty() : Optional.of(updates.getLast());
    }

    @Override
    public Optional<MaybeInaccessibleMessage> getCallbackMessage() {
        return getCurrentUpdate().flatMap(UpdateWrapper::getCallbackMessage).or(this::getOpeningCallbackMessage);
    }

    @Override
    public DynamicParameters getDynamicParams() {
        return getCurrentUpdate().or(() -> Optional.ofNullable(openingUpdate))
            .map(UpdateWrapper::getDynamicParams)
            .orElseGet(DynamicParameters::empty);
    }

    public boolean hasCommand() {
        return command;
    }

    /** Whether the conversation is in a group or supergroup. */
    public boolean inGroup() {
        return openingUpdate != null && GroupChats.isGroup(openingUpdate.getChatType());
    }

    @Override
    public boolean isEphemeral() {
        return inGroup() && openingUpdate.isEphemeral();
    }

    /** A command conversation that has not closed. */
    public boolean isOpen() {
        return command && state != ContextState.close;
    }

    /** The prompt the current update taps or replies to, if it is one of the conversation's. */
    public Optional<Prompt> answeredPrompt() {
        return getCurrentUpdate().flatMap(ConversationState::targetRef)
            .flatMap(ref -> prompts.stream().filter(prompt -> prompt.ref().equals(ref)).findFirst());
    }

    /** The prompt recorded last; a prompt shown again for the parameter it asked keeps its place. */
    public Optional<Prompt> latestPrompt() {
        return prompts.isEmpty() ? Optional.empty() : Optional.of(prompts.getLast());
    }

    /** The parameter the current step asks; {@code null} when it asks none. */
    public ConversationState asking(AskedParameter asked) {
        this.asking = asked;
        return this;
    }

    /** Puts {@code values} from {@code position} on, replacing what is there; the latest update's answers are used up. */
    public ConversationState write(int position, List<String> values) {
        put(answers, position, values);
        trimTail(answers);
        pendingAnswersCommitted = true;
        return this;
    }

    /** All the answers at once; the latest update's answers are used up. */
    public ConversationState replaceAnswers(List<String> replacement) {
        answers.clear();
        answers.addAll(replacement);
        trimTail(answers);
        pendingAnswersCommitted = true;
        return this;
    }

    /** The latest update's answers are not written. */
    public ConversationState dropPending() {
        pendingAnswersCommitted = true;
        return this;
    }

    public ConversationState clearAnswer(int position) {
        if (position < answers.size()) {
            answers.set(position, null);
            trimTail(answers);
        }
        return this;
    }

    /** Drops every answer, the latest update's too. */
    public ConversationState clearAnswers() {
        answers.clear();
        pendingAnswersCommitted = true;
        return this;
    }

    /** Drops the answers written so far; the latest update's are still to be written. */
    public ConversationState clearCommittedAnswers() {
        answers.clear();
        return this;
    }

    /** Asks the parameter at {@code position} in this step, even if it is answered. */
    public ConversationState requestAsk(int position) {
        this.requestedPosition = position;
        return this;
    }

    public OptionalInt getRequestedPosition() {
        return requestedPosition == null ? OptionalInt.empty() : OptionalInt.of(requestedPosition);
    }

    /** The first position without an answer: the end of the answers when there is no gap. */
    public int firstGap() {
        var gap = answers.indexOf(null);
        return gap < 0 ? answers.size() : gap;
    }

    /** Whether {@code prompt} is one of the conversation's prompts, kept ones included. */
    public boolean asked(MessageRef prompt) {
        return prompts.stream().anyMatch(recorded -> recorded.ref().equals(prompt));
    }

    public ContextState getState() {
        return state;
    }

    public ConversationState startProgress() {
        state = ContextState.progress;
        return this;
    }

    public ConversationState close() {
        state = ContextState.close;
        return this;
    }

    /** Puts {@code filler} at each committed position below {@code count} that has no answer. */
    public ConversationState fillAnswers(int count, String filler) {
        for (int i = 0; i < count; i++) {
            if (i >= answers.size()) {
                answers.add(filler);
            } else if (answers.get(i) == null) {
                answers.set(i, filler);
            }
        }
        return this;
    }

    public ConversationState addUpdate(UpdateWrapper update) {
        Assert.isTrue(!update.isCommand(), "Command should create new context");
        updates.add(update);
        pendingAnswersCommitted = false;
        requestedPosition = null;
        return this;
    }

    /**
     * A fresh conversation from the opening command, latest update {@code update}, that keeps this one's question
     * messages and updates, so its close still deletes what came before the refresh.
     */
    public ConversationState refresh(UpdateWrapper update) {
        var refreshed = forCommand(openingUpdate);
        refreshed.questionMessages.addAll(questionMessages);
        refreshed.prompts.addAll(prompts);
        refreshed.kept.addAll(kept);
        refreshed.deleted.addAll(deleted);
        refreshed.card = card;
        refreshed.updates.addAll(updates);
        return refreshed.addUpdate(update);
    }

    /**
     * Records a message the current step sent or edited as a prompt for the parameter the step asks. An edit that
     * asks what the prompt asked already leaves it where it was, so it does not become the latest.
     */
    public ConversationState addQuestionMessage(Message message) {
        Objects.requireNonNull(message, "Message is null");
        questionMessages.add(message);
        var ref = refOf(message);
        if (ref != null) {
            recordPrompt(ref);
            if (asking != null) {
                shown.put(asking.name(), message);
            }
        }
        return this;
    }

    /**
     * Records a message the current step showed by editing it as a prompt for the parameter the step asks. It is kept
     * when the conversation ends, unless the conversation sent it as a prompt.
     */
    public ConversationState addKeptPrompt(MessageRef ref) {
        Objects.requireNonNull(ref, "Message ref is null");
        if (questionMessages.stream().noneMatch(question -> ref.equals(refOf(question)))) {
            kept.add(ref);
        }
        return recordPrompt(ref);
    }

    /**
     * Makes {@code message}, sent by a screen prompt's card step, the conversation's card, kept at the end. A card an
     * earlier prompt sent is deleted at the end instead, unless the step removed it already.
     */
    public ConversationState moveCard(Message message, boolean previousRemoved) {
        Objects.requireNonNull(message, "Message is null");
        if (card != null) {
            kept.remove(refOf(card));
            if (!previousRemoved) {
                questionMessages.add(card);
            }
        }
        card = message;
        var ref = refOf(message);
        if (ref != null) {
            kept.add(ref);
            recordPrompt(ref);
        }
        return this;
    }

    /** The card screens are shown on: the message a screen prompt moved it to, else the opening card. */
    public Optional<MessageRef> getCardRef() {
        return card != null ? Optional.ofNullable(refOf(card)) : getOpeningCallbackMessageRef();
    }

    /** The card's message: the one a screen prompt moved it to, else the opening card. */
    public Optional<MaybeInaccessibleMessage> getCardMessage() {
        return card != null ? Optional.of(card) : getOpeningCallbackMessage();
    }

    /** Whether the message is left in the chat when the conversation ends. */
    public boolean isKept(MessageRef ref) {
        return kept.contains(ref);
    }

    /** The message that shows the parameter {@code name}: the one recorded last while it was asked. */
    public Optional<Message> shownMessage(String name) {
        return Optional.ofNullable(shown.get(name));
    }

    /** The answer the value message {@code ref} shows; empty for a prompt. */
    public Optional<String> shownValue(MessageRef ref) {
        return Optional.ofNullable(values.get(ref));
    }

    /** The message {@code ref} shows a form field's {@code answer}. */
    public ConversationState showsValue(MessageRef ref, String answer) {
        values.put(ref, answer);
        return this;
    }

    /** The message {@code ref} shows a field's prompt. */
    public ConversationState showsPrompt(MessageRef ref) {
        values.remove(ref);
        return this;
    }

    /** The fields of the form the step shows, in template order; empty when it shows none. */
    public ConversationState showsForm(List<AskedParameter> fields) {
        formFields = List.copyOf(fields);
        return this;
    }

    public List<AskedParameter> getFormFields() {
        return formFields;
    }

    /**
     * The form field a typed message that replies to no prompt answers: the first open one whose message has no
     * buttons, else the first open one; empty for a tap, or when no form is shown.
     */
    public Optional<AskedParameter> typedField() {
        if (getCurrentUpdate().filter(update -> update.getUpdate().hasMessage()).isEmpty()) {
            return Optional.empty();
        }
        var committed = getCommittedAnswers();
        var open = formFields.stream()
            .filter(field -> field.position() >= committed.size() || committed.get(field.position()) == null)
            .toList();
        return open.stream()
            .filter(field -> shownMessage(field.name()).filter(message -> message.getReplyMarkup() == null).isPresent())
            .findFirst()
            .or(() -> open.stream().findFirst());
    }

    /** The step deleted {@code ref}: it shows and asks nothing any more, and the close does not delete it again. */
    public ConversationState markDeleted(MessageRef ref) {
        questionMessages.removeIf(question -> ref.equals(refOf(question)));
        prompts.removeIf(prompt -> prompt.ref().equals(ref));
        shown.values().removeIf(message -> ref.equals(refOf(message)));
        values.remove(ref);
        deleted.add(ref);
        return this;
    }

    public boolean isDeleted(MessageRef ref) {
        return deleted.contains(ref);
    }

    public List<Message> getQuestionMessages() {
        return Collections.unmodifiableList(questionMessages);
    }

    public List<UpdateWrapper> getUpdates() {
        return Collections.unmodifiableList(updates);
    }

    /**
     * The answers the latest update carries, not yet written into the committed ones. Empty once they are written
     * or dropped, until the next {@link #addUpdate}.
     */
    public List<String> getPendingArguments() {
        if (pendingAnswersCommitted) {
            return List.of();
        }
        return getCurrentUpdate().map(UpdateWrapper::getAnswers).orElse(List.of());
    }

    /** The card of {@code context}: a conversation's own, else the opening card of any other context. */
    static Optional<MessageRef> cardRefOf(CommandContext context) {
        return context instanceof ConversationState conversation
            ? conversation.getCardRef()
            : context.getOpeningCallbackMessageRef();
    }

    /** The card's message of {@code context}: a conversation's own, else the opening card of any other context. */
    static Optional<MaybeInaccessibleMessage> cardMessageOf(CommandContext context) {
        return context instanceof ConversationState conversation
            ? conversation.getCardMessage()
            : context.getOpeningCallbackMessage();
    }

    /**
     * Records {@code ref} as a prompt of the parameter the current step asks: a new one, or one asking another
     * parameter, becomes the latest; one asking what it asked already keeps its place.
     */
    private ConversationState recordPrompt(MessageRef ref) {
        var known = prompts.stream().filter(prompt -> prompt.ref().equals(ref)).findFirst();
        if (known.isPresent() && Objects.equals(known.get().asked(), asking)) {
            return this;
        }
        known.ifPresent(prompts::remove);
        prompts.add(new Prompt(ref, asking));
        return this;
    }

    /**
     * Where the latest update's answers go: its {@code #at}, else the first position without an answer for a refresh,
     * else the prompt it answers, else a form's {@link #typedField}, else the latest prompt, else the first position
     * without an answer.
     */
    private int pendingPosition() {
        var explicit = getCurrentUpdate().map(update -> update.getDynamicParams().getAnswerPosition())
            .orElse(OptionalInt.empty());
        if (explicit.isPresent()) {
            return explicit.getAsInt();
        }
        if (getCurrentUpdate().map(update -> update.getDynamicParams().needRefreshContext()).orElse(false)) {
            return firstGap();
        }
        var answered = answeredPrompt();
        if (answered.isPresent()) {
            return answered.get().asked() == null ? firstGap() : answered.get().asked().position();
        }
        var typed = typedField();
        if (typed.isPresent()) {
            return typed.get().position();
        }
        return latestPrompt().map(Prompt::asked).map(AskedParameter::position).orElseGet(this::firstGap);
    }

    private static Optional<MessageRef> targetRef(UpdateWrapper update) {
        var telegramUpdate = update.getUpdate();
        if (telegramUpdate.hasCallbackQuery()) {
            return GroupChats.tappedPrompt(update);
        }
        if (telegramUpdate.hasMessage() && telegramUpdate.getMessage().getReplyToMessage() != null) {
            return GroupChats.repliedToRef(telegramUpdate.getMessage().getReplyToMessage());
        }
        return Optional.empty();
    }

    private static void put(List<String> target, int position, List<String> values) {
        if (values.isEmpty()) {
            return;
        }
        while (target.size() < position + values.size()) {
            target.add(null);
        }
        for (int i = 0; i < values.size(); i++) {
            target.set(position + i, values.get(i));
        }
    }

    private static List<String> trimmed(List<String> list) {
        var copy = new ArrayList<>(list);
        trimTail(copy);
        return Collections.unmodifiableList(copy);
    }

    private static void trimTail(List<String> list) {
        while (!list.isEmpty() && list.getLast() == null) {
            list.removeLast();
        }
    }

    /** The message's ref; {@code null} when Telegram's data makes none, as for a message without a chat. */
    static MessageRef refOf(Message message) {
        if (message.getChat() == null) {
            return null;
        }
        try {
            return MessageRef.of(message);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    /** A prompt the conversation sent, and the parameter it asks; {@code asked} is {@code null} when it asks none. */
    public record Prompt(MessageRef ref, AskedParameter asked) {
    }
}
