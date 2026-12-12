package com.videoagent.jobs;

import java.util.function.Consumer;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Rules shared by the three kinds of background job (transcribe, analyze, clip).
 *
 * The status column in the DB is the truth; the pools only hold what is in flight. Each run counts itself
 * in the row's attempts BEFORE it starts working. After a restart the unfinished rows are submitted again,
 * up to MAX_ATTEMPTS: without the limit, one video that crashes the server would crash it on every start.
 */
@Component
public class Jobs {

    public static final int MAX_ATTEMPTS = 3;
    public static final String GAVE_UP =
            "Interrupted " + MAX_ATTEMPTS + " times by server restarts, please start it again.";
    private static final String BUSY = "The server is busy, please try again later.";

    private volatile boolean stopping;

    @EventListener(ContextClosedEvent.class)
    void onShutdown() {
        stopping = true;
    }

    /** A job that fails while the server is stopping was interrupted, not broken: leave it to be resumed. */
    public boolean stopping() {
        return stopping;
    }

    /** Hands a job to its pool. If the pool is full, the row is marked failed and the caller gets 429. */
    public static void submit(Runnable asyncCall, Consumer<String> markFailed) {
        try {
            asyncCall.run();
        } catch (TaskRejectedException e) {
            markFailed.accept(BUSY);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, BUSY);
        }
    }

    /** Called at startup for a row whose job did not finish. */
    public static void resume(int attempts, Runnable asyncCall, Consumer<String> markFailed) {
        if (attempts >= MAX_ATTEMPTS) {
            markFailed.accept(GAVE_UP);
            return;
        }
        try {
            asyncCall.run();
        } catch (TaskRejectedException e) {
            markFailed.accept(BUSY);
        }
    }
}
