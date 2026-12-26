package satcol.assessment;

import satcol.catalog.feed.CatalogService;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;

/** Runs assessments in the background, one at a time, and owns the threads for all heavy work. */
public final class AssessmentRunner {
    /** Called on background threads, even for a replaced run: check the run id. */
    public interface Listener {
        void stage(String runId, String stage);

        void started(Assessment assessment);

        void delta(Delta delta);

        /** The last call of every run, whatever its status. */
        void finished(Assessment assessment, List<ConjunctionEvent> events);
    }

    /** What one more block changed: events to add or replace, and ids to remove. */
    public record Delta(
            String runId,
            List<ConjunctionEvent> upserts,
            List<String> removed,
            double checkedSec,
            int failedObjects) {}

    private final CatalogService catalog;
    private final AssessmentStore store;
    private final ExecutorService runThread =
            Executors.newSingleThreadExecutor(
                    work -> {
                        Thread thread = new Thread(work, "assessment-runner");
                        thread.setDaemon(true);
                        return thread;
                    });
    private final ForkJoinPool screeningPool;

    private AssessmentRun current;
    private Future<?> currentWork;
    private int runs;

    public AssessmentRunner(CatalogService catalog, AssessmentStore store, int screeningThreads) {
        this.catalog = catalog;
        this.store = store;
        screeningPool =
                new ForkJoinPool(
                        Math.max(1, screeningThreads),
                        pool -> {
                            var thread =
                                    ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
                            thread.setName("screening-" + thread.getPoolIndex());
                            thread.setDaemon(true);
                            thread.setPriority(Thread.NORM_PRIORITY - 1);
                            return thread;
                        },
                        null,
                        false);
    }

    /** Runs other work on the screening threads; parallel streams inside it stay on them too. */
    public <T> Future<T> compute(Callable<T> work) {
        return screeningPool.submit(work);
    }

    public int screeningThreads() {
        return screeningPool.getParallelism();
    }

    public synchronized String start(Instant windowStart, Duration window, Listener listener) {
        cancel();
        String id = "run-" + ++runs + "-" + windowStart.getEpochSecond();
        current = new AssessmentRun(id, windowStart, window, listener, catalog, store, this);
        currentWork = runThread.submit(current);
        return id;
    }

    /** Stops the current run, if any. It still reports that it is finished. */
    public synchronized void cancel() {
        if (current == null) return;
        current.cancel();
        currentWork.cancel(true);
        current = null;
    }

    synchronized boolean isCurrent(String runId) {
        return current != null && current.id().equals(runId);
    }

    public void shutdown() {
        cancel();
        runThread.shutdownNow();
        screeningPool.shutdownNow();
    }
}
