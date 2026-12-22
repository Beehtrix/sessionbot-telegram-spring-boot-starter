package io.github.baevkir.sessionbot.internal;

import io.github.baevkir.sessionbot.MessageExecutor;
import io.github.baevkir.sessionbot.UpdateWrapper;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Answers each callback query once, so its button stops spinning: when its dispatch ends, or at a deadline from
 * its arrival if that comes first; not at all when the command answered it itself.
 */
@Slf4j
public final class CallbackAnswers {

    private static final Duration DEFAULT_LATE_ANSWER_TTL = Duration.ofMinutes(1);

    private final MessageExecutor messageExecutor;
    private final Duration timeout;
    private final Duration lateAnswerTtl;
    private final Scheduler scheduler;

    public CallbackAnswers(MessageExecutor messageExecutor, Duration timeout, Scheduler scheduler) {
        this(messageExecutor, timeout, DEFAULT_LATE_ANSWER_TTL, scheduler);
    }

    /**
     * {@code lateAnswerTtl} is how long the message showing a toast that comes after the deadline stays; not positive,
     * such an answer is dropped.
     */
    public CallbackAnswers(MessageExecutor messageExecutor, Duration timeout, Duration lateAnswerTtl,
                           Scheduler scheduler) {
        this.messageExecutor = messageExecutor;
        this.timeout = timeout;
        this.lateAnswerTtl = lateAnswerTtl;
        this.scheduler = scheduler;
    }

    public Duration lateAnswerTtl() {
        return lateAnswerTtl;
    }

    /** The answer an update owes: a callback query starts its deadline, anything else owes nothing. */
    public Pending arrived(UpdateWrapper update) {
        var query = update.getUpdate().getCallbackQuery();
        var pending = new Pending(update, query == null ? null : query.getId());
        if (pending.queryId != null) {
            pending.deadline.update(Mono.delay(timeout, scheduler)
                .subscribe(tick -> pending.answer(AnsweredBy.DEADLINE)));
        }
        return pending;
    }

    /** One update's answer, settled once its dispatch has ended. */
    public final class Pending {

        private final UpdateWrapper update;
        private final String queryId;
        private final AtomicReference<AnsweredBy> answeredBy = new AtomicReference<>();
        private final Disposable.Swap deadline = Disposables.swap();

        private Pending(UpdateWrapper update, String queryId) {
            this.update = update;
            this.queryId = queryId;
        }

        public UpdateWrapper update() {
            return update;
        }

        /**
         * Whether the command may send {@code answer}: yes for another query's answer, and for this tap's while it is
         * still unanswered (nothing more is then owed); no once the deadline has answered it.
         */
        public boolean claim(AnswerCallbackQuery answer) {
            if (queryId == null || !queryId.equals(answer.getCallbackQueryId())) {
                return true;
            }
            return answeredBy.compareAndSet(null, AnsweredBy.COMMAND);
        }

        /** Whether the deadline answered the tap, before the command did and before its dispatch ended. */
        public boolean answeredAtDeadline() {
            return answeredBy.get() == AnsweredBy.DEADLINE;
        }

        /** Stops the deadline and answers, unless the query is answered already. */
        public void settle() {
            deadline.dispose();
            answer(AnsweredBy.DISPATCH);
        }

        private void answer(AnsweredBy by) {
            if (queryId != null && answeredBy.compareAndSet(null, by)) {
                try {
                    messageExecutor.executeOrThrow(AnswerCallbackQuery.builder().callbackQueryId(queryId).build());
                } catch (TelegramApiException ex) {
                    // most often "query is too old": the tap took longer than Telegram waits
                    log.debug("Telegram refused the answer to tap {}", queryId, ex);
                }
            }
        }
    }

    /** Who answered a tap first. */
    private enum AnsweredBy { COMMAND, DEADLINE, DISPATCH }
}
