package io.github.baevkir.sessionbot.autoconfigure;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

@Data
@ConfigurationProperties(prefix = "sessionbot.telegram")
public class SessionBotProperties {
    /** The bot's Telegram API token; together with {@code bot-username} it activates the bot. */
    private String token;
    /**
     * The bot's Telegram user name, without the leading {@code @}; group commands addressed to another bot
     * ({@code /order@OtherBot}) are ignored.
     */
    private String botUsername;
    /** Bot-wide language tag for built-in labels (e.g. en, uk, ru). */
    private String language = "en";
    /** The zone the date and time prompts read today and now in. */
    private ZoneId timeZone = ZoneId.systemDefault();
    /** Whether the date and time prompts offer their quick answers; a parameter's own options show either way. */
    private boolean quickAnswers = true;
    /** Idle period after which an inactive chat's update stream is released. */
    private Duration chatIdleTtl = Duration.ofMinutes(30);
    /** Maximum number of chats processed concurrently (per-chat fan-out concurrency). */
    private int maxConcurrentChats = 256;
    /**
     * Commands that run without consulting the {@code AuthInterceptor} — typically an entry point such
     * as {@code start} that must run before the caller can be recognized. Empty by default.
     */
    private List<String> permitCommands = List.of();
    /**
     * How long each {@code FileDownloader} attempt waits for Telegram, which answers {@code getFile} only once it
     * has copied the file; an unanswered {@code getFile} is tried once more on a new connection. The client that
     * sends messages keeps OkHttp's 10 seconds.
     */
    private Duration fileTimeout = Duration.ofSeconds(15);

    /** How long a button tap may take before it is answered anyway, so its button stops spinning. */
    private Duration callbackAnswerTimeout = Duration.ofSeconds(3);
    /**
     * How long the message showing a toast that came after {@code callback-answer-timeout} stays; an alert's stays
     * until closed. Zero drops such an answer, as before 0.11.0.
     */
    private Duration lateAnswerTtl = Duration.ofMinutes(1);
    /** How long the reply showing a refusal to a typed message stays; zero keeps it until closed. */
    private Duration refusalTtl = Duration.ofMinutes(1);
    /**
     * The longest wait between attempts to register the bot while Telegram is unreachable at startup. The first
     * wait is 5 seconds and doubles.
     */
    private Duration registrationMaxBackoff = Duration.ofMinutes(5);
    /**
     * The kinds of update Telegram sends, by Telegram's names ({@code message}, {@code chat_member},
     * {@code message_reaction}, …). Empty, the default, is every kind but {@code chat_member},
     * {@code message_reaction} and {@code message_reaction_count}.
     */
    private List<String> allowedUpdates = List.of();
}
