package io.github.baevkir.sessionbot.i18n;

import io.github.baevkir.sessionbot.CommandContext;
import io.github.baevkir.sessionbot.fixtures.Fixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.telegram.telegrambots.meta.api.objects.User;

import java.time.DayOfWeek;
import java.util.List;
import java.util.Locale;

import static io.github.baevkir.sessionbot.text.Text.of;
import static io.github.baevkir.sessionbot.text.Text.t;
import static io.github.baevkir.sessionbot.text.Text.trusted;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BotLabelsTest {

    private BotLabels labels(Locale locale) {
        var ms = new ResourceBundleMessageSource();
        ms.setBasenames("sessionbot-labels");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        var parent = new ResourceBundleMessageSource();
        parent.setBasenames("test-consumer-labels");
        parent.setDefaultEncoding("UTF-8");
        parent.setFallbackToSystemLocale(false);
        ms.setParentMessageSource(parent);
        return new BotLabels(ms, userName -> locale);
    }

    @DisplayName("typed accessors resolve from the configured locale bundle")
    @Test
    void typedAccessorsResolve() {
        assertThat(labels(Locale.ENGLISH).helpTitle(null)).isEqualTo("Help");
        assertThat(labels(Locale.forLanguageTag("uk")).helpTitle(null)).isEqualTo("Довідка");
        assertThat(labels(Locale.ENGLISH).weekday(null, DayOfWeek.SUNDAY)).isEqualTo("Sun");
        assertThat(labels(Locale.forLanguageTag("uk")).weekday(null, DayOfWeek.SUNDAY)).isEqualTo("Нд");
    }

    @DisplayName("the close caption is translated")
    @Test
    void closeButtonIsTranslated() {
        assertThat(labels(Locale.ENGLISH).closeButton()).isEqualTo("Close");
        assertThat(labels(Locale.forLanguageTag("uk")).closeButton()).isEqualTo("Закрити");
        assertThat(labels(Locale.forLanguageTag("ru")).closeButton()).isEqualTo("Закрыть");
    }

    @DisplayName("the quick answers are translated")
    @Test
    void quickAnswersAreTranslated() {
        var english = labels(Locale.ENGLISH);
        assertThat(List.of(english.today(null), english.tomorrow(null), english.dayAfterTomorrow(null), english.now(null)))
            .containsExactly("Today", "Tomorrow", "In 2 days", "Now");
        var ukrainian = labels(Locale.forLanguageTag("uk"));
        assertThat(List.of(ukrainian.today(null), ukrainian.tomorrow(null), ukrainian.dayAfterTomorrow(null), ukrainian.now(null)))
            .containsExactly("Сьогодні", "Завтра", "Післязавтра", "Зараз");
        var russian = labels(Locale.forLanguageTag("ru"));
        assertThat(List.of(russian.today(null), russian.tomorrow(null), russian.dayAfterTomorrow(null), russian.now(null)))
            .containsExactly("Сегодня", "Завтра", "Послезавтра", "Сейчас");
    }

    @DisplayName("the form's labels are translated")
    @Test
    void theFormLabelsExistInEveryLanguage() {
        for (var language : List.of("en", "uk", "ru")) {
            var labels = labels(Locale.forLanguageTag(language));
            assertThat(labels.formValue(null, "Due", "—")).isEqualTo("Due: —");
            assertThat(labels.formSkipped(null)).isEqualTo("—");
        }
        assertThat(labels(Locale.ENGLISH).formChange(null)).isEqualTo("Change");
        assertThat(labels(Locale.forLanguageTag("uk")).formChange(null)).isEqualTo("Змінити");
        assertThat(labels(Locale.forLanguageTag("ru")).formChange(null)).isEqualTo("Изменить");
    }

    @DisplayName("missingParameter formats the field argument")
    @Test
    void missingParameterFormatsArg() {
        assertThat(labels(Locale.ENGLISH).missingParameter(null, "product"))
            .isEqualTo("Please provide the field 'product'.");
    }

    @DisplayName("resolve: {key} resolves from the parent message source")
    @Test
    void resolveKnownKey() {
        assertThat(labels(Locale.ENGLISH).resolve("{consumer.greeting}", (User) null)).isEqualTo("Hello");
    }

    @DisplayName("resolve: unknown {key} falls back to the literal; {key:default} uses the default")
    @Test
    void resolveFallbacks() {
        assertThat(labels(Locale.ENGLISH).resolve("{missing.key}", (User) null)).isEqualTo("{missing.key}");
        assertThat(labels(Locale.ENGLISH).resolve("{missing.key:Fallback}", (User) null)).isEqualTo("Fallback");
    }

    @DisplayName("resolve: literal and partial-brace text pass through unchanged")
    @Test
    void resolveLiteral() {
        assertThat(labels(Locale.ENGLISH).resolve("Health check", (User) null)).isEqualTo("Health check");
        assertThat(labels(Locale.ENGLISH).resolve("Order {0} items", (User) null)).isEqualTo("Order {0} items");
    }

    @DisplayName("resolve(text, user) and resolve(text, context) hand the User to the LocaleProvider")
    @Test
    void resolveByUser() {
        var ms = new ResourceBundleMessageSource();
        ms.setBasenames("sessionbot-labels");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        var labels = new BotLabels(ms, user ->
            user != null && "bob".equals(user.getUserName()) ? Locale.forLanguageTag("uk") : Locale.ENGLISH);

        assertThat(labels.resolve("{help.title}", Fixtures.user("bob"))).isEqualTo("Довідка");
        assertThat(labels.resolve("{help.title}", Fixtures.user("alice"))).isEqualTo("Help");
        assertThat(labels.resolve("{help.title}", (User) null)).isEqualTo("Help");
        var bobsContext = CommandContext.of(Fixtures.messageUpdate(1, Fixtures.CHAT_ID, 100, "/order"));
        assertThat(labels.resolve("{help.title}", bobsContext)).isEqualTo("Help"); // Fixtures' sender is "tester"
    }

    @Test
    @DisplayName("notAnOption asks to choose one of the options, in the bot's language")
    void notAnOptionInUkrainian() {
        assertThat(labels(Locale.forLanguageTag("uk")).notAnOption(null, "size"))
            .isEqualTo("Будь ласка, оберіть один із варіантів для поля 'size'.");
    }

    @Test
    @DisplayName("html resolves a Text's labels in the viewer's locale and escapes their arguments")
    void htmlResolvesLabelsInTheViewersLocale() {
        assertThat(labels(Locale.ENGLISH).html(of(t("consumer.card", "A&B", 3)), null))
            .isEqualTo("<b>A&amp;B</b> · members: 3");
        assertThat(labels(Locale.forLanguageTag("uk")).html(of(t("consumer.card", "A&B", 3)), null))
            .endsWith("учасників: 3");
    }

    @Test
    @DisplayName("resolveLabels keeps a Text, its labels resolved")
    void resolveLabelsKeepsAText() {
        assertThat(labels(Locale.ENGLISH).resolveLabels(of("» ", t("consumer.greeting")), null))
            .isEqualTo(of("» ", trusted("Hello")));
    }

    @Test
    @DisplayName("resolve(String, User) is the only resolve taking a user, so a stub with any() still compiles")
    void resolveTakingAUserIsNotOverloaded() {
        var labels = mock(BotLabels.class);
        when(labels.resolve(any(), any(User.class))).thenReturn("stubbed");
        assertThat(labels.resolve("{consumer.greeting}", Fixtures.user("ann"))).isEqualTo("stubbed");
    }

    @Test
    @DisplayName("a label missing from every bundle fails")
    void anUnknownLabelFails() {
        assertThatThrownBy(() -> labels(Locale.ENGLISH).html(t("consumer.missing"), null))
            .isInstanceOf(NoSuchMessageException.class);
    }

    @Test
    void staleActionIsTranslated() {
        assertThat(labels(Locale.ENGLISH).staleAction(null)).isEqualTo("This button is out of date");
        assertThat(labels(Locale.forLanguageTag("uk")).staleAction(null)).isEqualTo("Ця кнопка застаріла");
        assertThat(labels(Locale.forLanguageTag("ru")).staleAction(null)).isEqualTo("Эта кнопка устарела");
    }

    @Test
    void invalidAnswerIsTranslated() {
        assertThat(labels(Locale.ENGLISH).invalidAnswer(null, "count"))
            .isEqualTo("Please enter a valid value for the field 'count'.");
        assertThat(labels(Locale.forLanguageTag("uk")).invalidAnswer(null, "count"))
            .isEqualTo("Будь ласка, введіть коректне значення для поля 'count'.");
        assertThat(labels(Locale.forLanguageTag("ru")).invalidAnswer(null, "count"))
            .isEqualTo("Пожалуйста, введите корректное значение для поля 'count'.");
    }
}
