package io.github.baevkir.sessionbot.fixtures;

import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.DynamicParameters;
import io.github.baevkir.sessionbot.UpdateWrapper;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import reactor.core.publisher.Mono;

import java.time.Duration;

@BotCommand(value = "echo", description = "Echo fixture")
@SuppressWarnings("removal")
public class EchoCommand {

    @CommandMethod
    public SendMessage defaultMethod() {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("default").build();
    }

    @CommandMethod(arguments = "wrapCommand")
    public SendMessage wrapCommand(UpdateWrapper command) {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("command:" + command.getCommand()).build();
    }

    @CommandMethod(arguments = "wrapUpdate")
    public SendMessage wrapUpdate(UpdateWrapper update) {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("update-wrapper:" + (update == null)).build();
    }

    @CommandMethod(arguments = "rawUpdate")
    public SendMessage rawUpdate(Update update) {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("raw-update:" + (update == null)).build();
    }

    @CommandMethod(arguments = "fromUser")
    public SendMessage fromUser(User from) {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("from:" + (from == null ? "null" : from.getUserName())).build();
    }

    @CommandMethod(arguments = "chat")
    public SendMessage chat(String chatId) {
        return SendMessage.builder().chatId(chatId).text("chat:" + chatId).build();
    }

    @CommandMethod(arguments = "dyn")
    public SendMessage dyn(DynamicParameters params) {
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("dyn:" + params.hasParam("approved")).build();
    }

    @CommandMethod(arguments = "ctx")
    public SendMessage ctx(CommandContext context) {
        return SendMessage.builder().chatId(context.getChatId()).text("ctx:" + context.getCommand()).build();
    }

    @CommandMethod(arguments = "sent")
    public Mono<Message> sent() {
        return Mono.just(Fixtures.message(Fixtures.CHAT_ID, 500, "sent"));
    }

    @CommandMethod(arguments = "sentAfter&{word}")
    public Mono<Message> sentAfter(@Parameter("word") String word) {
        return Mono.just(Fixtures.message(Fixtures.CHAT_ID, 501, word));
    }

    @CommandMethod(arguments = "card&{word}")
    public SendMessage card(@Parameter("word") String word, CommandContext context) {
        var card = context.getOpeningCallbackMessage().map(MaybeInaccessibleMessage::getMessageId).orElse(null);
        return SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("card:" + card).build();
    }

    @CommandMethod(arguments = "toast")
    public AnswerCallbackQuery toast(UpdateWrapper command) {
        return AnswerCallbackQuery.builder()
            .callbackQueryId(command.getUpdate().getCallbackQuery().getId())
            .text("Saved")
            .build();
    }

    @CommandMethod(arguments = "hang")
    public Mono<SendMessage> hang() {
        return Mono.never();
    }

    @CommandMethod(arguments = "toastAfter&{word}")
    public AnswerCallbackQuery toastAfter(@Parameter("word") String word, CommandContext context) {
        var tap = context.getCurrentUpdate().orElse(context.getCommandUpdate());
        return AnswerCallbackQuery.builder()
            .callbackQueryId(tap.getUpdate().getCallbackQuery().getId())
            .text("Saved " + word)
            .build();
    }

    @CommandMethod(arguments = "later")
    public Mono<SendMessage> later() {
        return Mono.delay(Duration.ofSeconds(1)).thenReturn(SendMessage.builder().chatId(Fixtures.CHAT_ID + "").text("later").build());
    }

    @CommandMethod(arguments = "toastLater")
    public Mono<AnswerCallbackQuery> toastLater(UpdateWrapper command) {
        return Mono.delay(Duration.ofSeconds(2)).map(tick -> AnswerCallbackQuery.builder()
            .callbackQueryId(command.getUpdate().getCallbackQuery().getId())
            .text("Late")
            .build());
    }
}
