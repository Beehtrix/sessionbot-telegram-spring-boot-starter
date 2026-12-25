package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.SentMessage;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.methods.SetMyProfilePhoto;
import org.telegram.telegrambots.meta.api.methods.botapimethods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.botapimethods.PartialBotApiMethod;
import org.telegram.telegrambots.meta.api.methods.business.SetBusinessAccountProfilePhoto;
import org.telegram.telegrambots.meta.api.methods.groupadministration.SetChatPhoto;
import org.telegram.telegrambots.meta.api.methods.send.CallbackReplyMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMediaGroup;
import org.telegram.telegrambots.meta.api.methods.send.SendPaidMedia;
import org.telegram.telegrambots.meta.api.methods.stickers.AddStickerToSet;
import org.telegram.telegrambots.meta.api.methods.stickers.CreateNewStickerSet;
import org.telegram.telegrambots.meta.api.methods.stickers.ReplaceStickerInSet;
import org.telegram.telegrambots.meta.api.methods.stickers.UploadStickerFile;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditEphemeralMessageMedia;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageMedia;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.message.SendMessageResult;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import java.io.Serializable;

/**
 * Default {@link MessageExecutor} dispatching over a thread-safe {@link TelegramClient}: a {@code BotApiMethod} goes
 * to the generic {@code execute}, a send that answers with a message to {@code executeWithResult}, and the other
 * multipart methods to their own {@code execute} overloads. {@code SetWebhook} is deliberately unsupported, since the
 * bot runs on long polling.
 */
@Slf4j
public class TelegramClientMessageExecutor implements MessageExecutor {

    private static final String EXPECTED_TRUE = "Unable to deserialize response: expected true";

    private final TelegramClient telegramClient;
    private final ErrorHandlerFactory errorHandler;

    public TelegramClientMessageExecutor(TelegramClient telegramClient, ErrorHandlerFactory errorHandler) {
        this.telegramClient = telegramClient;
        this.errorHandler = errorHandler;
    }

    @Override
    public <T extends Serializable> T execute(PartialBotApiMethod<T> message) {
        try {
            return executeOrThrow(message);
        } catch (UnsupportedOperationException ex) {
            log.warn("Unsupported message type {}; routing through error handler", message.getClass().getSimpleName());
            errorHandler.handle(ex).subscribe(this::executeAnswer);
            return null;
        } catch (TelegramApiException ex) {
            log.error("Cannot execute message in chat (type={})", message.getClass().getSimpleName(), ex);
            return null;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Serializable> T executeOrThrow(PartialBotApiMethod<T> message) throws TelegramApiException {
        log.debug("Executing {}", message.getClass().getSimpleName());
        if (message instanceof CallbackReplyMethod reply && reply.isCallbackOnly()) {
            throw new TelegramApiException("A callback-only reply (" + message.getClass().getSimpleName()
                + ") has no message: send it with sendOrThrow");
        }
        return switch (message) {
            case BotApiMethod<?> botApiMethod -> telegramClient.execute((BotApiMethod<T>) botApiMethod);
            case CallbackReplyMethod reply -> (T) sendWithResult(reply, message);
            case SendMediaGroup sendMediaGroup -> (T) telegramClient.execute(sendMediaGroup);
            case SendPaidMedia sendPaidMedia -> (T) telegramClient.execute(sendPaidMedia);
            case EditMessageMedia editMessageMedia -> (T) telegramClient.execute(editMessageMedia);
            case EditEphemeralMessageMedia editEphemeralMedia -> (T) telegramClient.execute(editEphemeralMedia);
            case SetChatPhoto setChatPhoto -> (T) telegramClient.execute(setChatPhoto);
            case SetMyProfilePhoto setMyProfilePhoto -> (T) telegramClient.execute(setMyProfilePhoto);
            case SetBusinessAccountProfilePhoto setProfilePhoto -> (T) telegramClient.execute(setProfilePhoto);
            case CreateNewStickerSet createNewStickerSet -> (T) telegramClient.execute(createNewStickerSet);
            case AddStickerToSet addStickerToSet -> (T) telegramClient.execute(addStickerToSet);
            case ReplaceStickerInSet replaceStickerInSet -> (T) telegramClient.execute(replaceStickerInSet);
            case UploadStickerFile uploadStickerFile -> (T) telegramClient.execute(uploadStickerFile);
            default -> throw new UnsupportedOperationException(
                "Message type " + message.getClass().getSimpleName() + " is not supported");
        };
    }

    @Override
    public SentMessage sendOrThrow(PartialBotApiMethod<Message> method) throws TelegramApiException {
        if (method instanceof CallbackReplyMethod reply && reply.isCallbackOnly()) {
            log.debug("Sending callback-only {}", method.getClass().getSimpleName());
            return SentMessage.of(callbackOnlyResultOf(reply, method));
        }
        return SentMessage.of(executeOrThrow(method));
    }

    /** An error handler's answer: a method is executed; anything else needs a conversation to be shown in. */
    private void executeAnswer(Object answer) {
        if (answer instanceof PartialBotApiMethod<?> method) {
            execute(method);
        } else {
            log.warn("{} cannot be shown outside a conversation, so it is not sent", answer.getClass().getSimpleName());
        }
    }

    /**
     * What a callback-only reply gave. telegrambots 10.4 expects {@code true}, but Telegram answers with the message
     * it showed, which telegrambots then fails to read (rubenlagus/TelegramBots#1625): the reply was sent all the same.
     */
    private SendMessageResult callbackOnlyResultOf(CallbackReplyMethod reply, PartialBotApiMethod<?> method)
        throws TelegramApiException {
        try {
            return resultOf(reply, method);
        } catch (TelegramApiRequestException ex) {
            if (ex.getApiResponse() != null || !EXPECTED_TRUE.equals(ex.getMessage())) {
                throw ex;
            }
            log.debug("Sent callback-only {}; telegrambots cannot read Telegram's answer to it",
                method.getClass().getSimpleName());
            return SendMessageResult.callbackSuccess();
        }
    }

    /** Sends with {@code executeWithResult} and returns the message sent; one that answers with none fails. */
    private Message sendWithResult(CallbackReplyMethod reply, PartialBotApiMethod<?> method) throws TelegramApiException {
        var result = resultOf(reply, method);
        if (result.getMessage() == null) {
            throw new TelegramApiException("Sending " + method.getClass().getSimpleName() + " returned no message");
        }
        return result.getMessage();
    }

    /** What {@code executeWithResult} answered; a client without it, or one that answers with nothing, fails. */
    private SendMessageResult resultOf(CallbackReplyMethod reply, PartialBotApiMethod<?> method)
        throws TelegramApiException {
        var name = method.getClass().getSimpleName();
        SendMessageResult result;
        try {
            result = telegramClient.executeWithResult(reply);
        } catch (UnsupportedOperationException ex) {
            throw new TelegramApiException("The TelegramClient does not implement executeWithResult, which sends "
                + name + " since telegrambots 10.4", ex);
        }
        if (result == null) {
            throw new TelegramApiException("Sending " + name + " returned nothing");
        }
        return result;
    }
}
