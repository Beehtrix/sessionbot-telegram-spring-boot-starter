package io.github.baevkir.sessionbot.fixtures;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.annotation.BotCommand;
import io.github.baevkir.sessionbot.annotation.CommandMethod;
import io.github.baevkir.sessionbot.annotation.Parameter;
import io.github.baevkir.sessionbot.annotation.Rendering;
import io.github.baevkir.sessionbot.annotation.RenderingOption;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@BotCommand(value = "order", description = "Order fixture", hidden = false)
@SuppressWarnings("removal")
public class OrderCommand {

    private final List<String> capturedContextAnswers = new ArrayList<>();

    @CommandMethod(arguments = "buy&{product}")
    public Mono<SendMessage> buy(@Parameter("product") String product, CommandContext context) {
        capturedContextAnswers.clear();
        capturedContextAnswers.addAll(context.getAnswers());
        return Mono.just(SendMessage.builder().chatId(context.getChatId()).text("buy:" + product).build());
    }

    @CommandMethod(arguments = "qty&{count}")
    public SendMessage qty(@Parameter("count") Long count, String chatId) {
        return SendMessage.builder().chatId(chatId).text("qty:" + count).build();
    }

    @CommandMethod(arguments = "schedule&{date}")
    public SendMessage schedule(@Parameter("date") LocalDate date, String chatId) {
        return SendMessage.builder().chatId(chatId).text("date:" + date).build();
    }

    @CommandMethod(arguments = "note&{required}&{optional}")
    public SendMessage note(
        @Parameter("required") String required,
        @Parameter(value = "optional", required = false) String optional, String chatId) {
        return SendMessage.builder().chatId(chatId).text("note:" + required + "/" + optional).build();
    }

    @CommandMethod(arguments = "size&{size}")
    public SendMessage size(@Parameter(value = "size", rendering = @Rendering(options = {
        @RenderingOption(value = "s", displayValue = "Small"),
        @RenderingOption(value = "m", displayValue = "Medium")}, onlyOptions = true)) String size, String chatId) {
        return SendMessage.builder().chatId(chatId).text("size:" + size).build();
    }

    @CommandMethod(arguments = "color&{color}")
    public SendMessage color(@Parameter("color") Color color, String chatId) {
        return SendMessage.builder().chatId(chatId).text("color:" + color).build();
    }

    @CommandMethod(arguments = "plan&{plan}")
    public SendMessage plan(@Parameter(value = "plan",
        rendering = @Rendering(optionsProvider = PlanOptions.class, onlyOptions = true)) String plan, String chatId) {
        return SendMessage.builder().chatId(chatId).text("plan:" + plan).build();
    }

    @CommandMethod(arguments = "tip&{tip}")
    public SendMessage tip(@Parameter(value = "tip", rendering = @Rendering(options = {
        @RenderingOption("5"), @RenderingOption("10")})) String tip, String chatId) {
        return SendMessage.builder().chatId(chatId).text("tip:" + tip).build();
    }

    @CommandMethod(arguments = "gift&{wrap}")
    public SendMessage gift(@Parameter(value = "wrap", required = false,
        rendering = @Rendering(options = {@RenderingOption("yes")}, onlyOptions = true)) String wrap, String chatId) {
        return SendMessage.builder().chatId(chatId).text("gift:" + wrap).build();
    }

    @CommandMethod(arguments = "tone&{tone}")
    public SendMessage tone(@Parameter("tone") Tone tone, String chatId) {
        return SendMessage.builder().chatId(chatId).text("tone:" + tone.name()).build();
    }

    @CommandMethod(arguments = "broken&{plan}")
    public SendMessage broken(@Parameter(value = "plan",
        rendering = @Rendering(optionsProvider = FailingOptions.class, onlyOptions = true)) String plan,
        String chatId) {
        return SendMessage.builder().chatId(chatId).text("broken:" + plan).build();
    }

    @CommandMethod(arguments = "book&{plan}&{qty}")
    public SendMessage book(@Parameter(value = "plan",
        rendering = @Rendering(optionsProvider = PlanOptions.class, onlyOptions = true)) String plan,
        @Parameter("qty") Long qty, String chatId) {
        return SendMessage.builder().chatId(chatId).text("book:" + plan + "/" + qty).build();
    }

    @CommandMethod(arguments = "name&{last}&{first}")
    public SendMessage name(@Parameter("first") String first, @Parameter("last") String last, String chatId) {
        return SendMessage.builder().chatId(chatId).text("name:" + first + "/" + last).build();
    }

    @CommandMethod(arguments = "pack&{label}&{weight}")
    public SendMessage pack(@Parameter("weight") Long weight,
                            @Parameter(value = "label", required = false) String label, String chatId) {
        var shown = label == null || label.isEmpty() ? "-" : label;
        return SendMessage.builder().chatId(chatId).text("pack:" + shown + "/" + weight).build();
    }

    @CommandMethod(arguments = "deliver&{street}&{house}")
    public SendMessage deliver(Delivery delivery, String chatId) {
        return SendMessage.builder().chatId(chatId).text("deliver:" + delivery.street() + "/" + delivery.house()).build();
    }

    @CommandMethod(arguments = "send&{carrier}&{name}&{street}&{house}")
    public SendMessage send(@Parameter("carrier") String carrier, Recipient recipient, Delivery delivery,
                            String chatId) {
        return SendMessage.builder().chatId(chatId)
            .text("send:" + carrier + "/" + recipient.name() + "/" + delivery.street() + "/" + delivery.house())
            .build();
    }

    @CommandMethod(arguments = "empty&{choice}")
    public SendMessage empty(@Parameter(value = "choice",
        rendering = @Rendering(optionsProvider = NoOptions.class, onlyOptions = true)) String choice, String chatId) {
        return SendMessage.builder().chatId(chatId).text("empty:" + choice).build();
    }

    public List<String> capturedContextAnswers() {
        return capturedContextAnswers;
    }

    public enum Color { RED, GREEN }

    public enum Tone {
        @JsonProperty("warm") WARM,
        @JsonProperty("cool") COOL
    }

    public record Delivery(String street, @Parameter(required = false) Long house) {
        public Delivery {
            if (house != null && house <= 0) {
                throw new IllegalArgumentException("house must be positive");
            }
        }
    }

    public record Recipient(String name) {
    }
}
