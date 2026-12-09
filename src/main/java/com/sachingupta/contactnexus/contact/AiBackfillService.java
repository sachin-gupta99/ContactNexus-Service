package com.sachingupta.contactnexus.contact;

import com.sachingupta.contactnexus.messaging.Outbox;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;

/**
 * Re-sends every contact and interaction to the AI service through the outbox,
 * so its vector store can be filled (or caught up) from existing data. Pages by
 * id, 200 rows per transaction, so one page's events commit together and a
 * failure part-way keeps what was already sent. Running it again is harmless:
 * the AI service skips events whose text hasn't changed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiBackfillService {

    private final ContactRepository contacts;
    private final InteractionRepository interactions;
    private final Outbox outbox;
    private final TransactionTemplate tx;

    public record Result(long contacts, long interactions) {
    }

    public Result run() {
        long c = replay(contacts::findTop200ByIdGreaterThanOrderByIdAsc, Contact::getId, outbox::contactUpdated);
        long i = replay(interactions::findTop200ByIdGreaterThanOrderByIdAsc, Interaction::getId, outbox::interactionLogged);
        log.info("AI backfill queued {} contact and {} interaction events", c, i);
        return new Result(c, i);
    }

    private <T> long replay(LongFunction<List<T>> page, Function<T, Long> id, Consumer<T> emit) {
        long total = 0;
        long lastId = 0;
        while (true) {
            long after = lastId;
            List<T> rows = tx.execute(s -> {
                List<T> found = page.apply(after);
                found.forEach(emit);
                return found;
            });
            if (rows == null || rows.isEmpty()) return total;
            total += rows.size();
            lastId = id.apply(rows.getLast());
        }
    }
}
