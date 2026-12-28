package dev.classrevive.mcp;

import dev.classrevive.engine.EngineResult;
import dev.classrevive.pipeline.JobListener;
import dev.classrevive.workbench.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/** Decompile jobs, one at a time (each runs several worker JVMs); the others wait their turn. */
final class Jobs {
    enum State { QUEUED, RUNNING, DONE, FAILED, CANCELLED }
    static final class Job {
        final String id; final DecompileRequest request;
        volatile State state = State.QUEUED; volatile String step = "waiting for the job before it", failure;
        volatile long started = System.nanoTime(), ended;
        private volatile Future<?> task;
        Job(String id, DecompileRequest request) { this.id = id; this.request = request; }
        Path output() { return request.output(); }
        boolean ended() { return state == State.DONE || state == State.FAILED || state == State.CANCELLED; }
        long seconds() { return ((ended() ? ended : System.nanoTime()) - started) / 1_000_000_000L; }
    }
    private static final int KEPT = 200;
    private final Map<String,Job> jobs = new LinkedHashMap<>();
    private final ExecutorService runner = Executors.newSingleThreadExecutor(work -> { var thread = new Thread(work, "decompile-jobs"); thread.setDaemon(true); return thread; });
    private int next = 1;

    synchronized Job submit(DecompileRequest request) {
        for (var job : jobs.values()) if (!job.ended() && job.output().equals(request.output())) throw new Tools.Problem("Job " + job.id + " is already writing to " + request.output());
        jobs.values().removeIf(job -> jobs.size() >= KEPT && job.ended());
        var job = new Job("job-" + next++, request);
        jobs.put(job.id, job);
        job.task = runner.submit(() -> run(job));
        return job;
    }
    private static void run(Job job) {
        synchronized (job) { if (job.ended()) return; job.state = State.RUNNING; job.started = System.nanoTime(); }
        State end = State.FAILED;
        try {
            job.step = "reading the input";
            new DecompileService().decompile(job.request, new JobListener() {
                @Override public void stage(Stage stage) {
                    job.step = switch (stage) {
                        case INTAKE -> "reading and checking the input"; case ENGINES -> "running the decompilers"; case STUBS -> "inferring missing libraries";
                        case SELECTION -> "recompiling and choosing the best source"; case PER_FILE -> "measuring file by file"; case FALLBACK -> "writing readable bytecode"; case REPORTS -> "writing the reports";
                    };
                }
                @Override public void engineFinished(EngineResult result) { job.step = "running the decompilers (" + result.engine() + ": " + result.status() + ")"; }
            });
            end = State.DONE;
        } catch (InterruptedException cancelled) { end = State.CANCELLED; }
        catch (dev.classrevive.pipeline.InputIdentifier.NoJavaException none) { job.failure = "No Java to decompile: " + none.getMessage() + "\n" + none.identification().text(); }
        catch (IOException | RuntimeException failure) { job.failure = failure instanceof java.nio.file.FileAlreadyExistsException ? "The output folder already exists: " + job.output() : String.valueOf(failure.getMessage()); }
        finally { finish(job, job.task != null && job.task.isCancelled() ? State.CANCELLED : end); }
    }
    private static void finish(Job job, State state) { synchronized (job) { if (job.ended()) return; job.ended = System.nanoTime(); job.state = state; job.notifyAll(); } }

    synchronized Job get(String id) { var job = jobs.get(id); if (job == null) throw new Tools.Problem("Unknown job: " + id + ". Results stay on disk: pass their folder to overview."); return job; }
    void cancel(Job job) {
        boolean queued; synchronized (job) { queued = job.state == State.QUEUED; }
        if (job.task != null) job.task.cancel(true);
        if (queued) finish(job, State.CANCELLED);
    }
    /** Waits up to {@code seconds} for the job to end, telling the client each new step. */
    static void await(Job job, int seconds, McpServer.Progress progress) throws InterruptedException {
        long until = System.nanoTime() + seconds * 1_000_000_000L; String told = null;
        synchronized (job) {
            while (!job.ended()) {
                if (!job.step.equals(told)) progress.step(told = job.step);
                long left = (until - System.nanoTime()) / 1_000_000L;
                if (left <= 0) return;
                job.wait(Math.min(left, 1000));
            }
        }
    }
    void close() { synchronized (this) { jobs.values().forEach(this::cancel); } runner.shutdownNow(); try { runner.awaitTermination(10, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); } }
}
