package com.example.billing.integration;

import com.example.billing.application.BillingException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Starts tasks at the same moment on separate threads (at most 10, the size of the connection pool) and collects
 * each result or refusal code.
 */
final class Concurrently {

    static final int MAX_THREADS = 10;

    private Concurrently() {
    }

    /** Outcome of one task: the returned value or the code of the refusal, or the class name of another failure. */
    record Outcome<T>(T value, String failure) {
    }

    static <T> List<Outcome<T>> run(List<Callable<T>> tasks) throws Exception {
        if (tasks.size() > MAX_THREADS) {
            throw new IllegalArgumentException("at most " + MAX_THREADS + " concurrent tasks");
        }
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Outcome<T>>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> outcome(start, task)));
            }
            start.countDown();
            List<Outcome<T>> outcomes = new ArrayList<>();
            for (Future<Outcome<T>> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private static <T> Outcome<T> outcome(CountDownLatch start, Callable<T> task) throws InterruptedException {
        start.await();
        try {
            return new Outcome<>(task.call(), null);
        } catch (BillingException ex) {
            return new Outcome<>(null, ex.code());
        } catch (Exception ex) {
            return new Outcome<>(null, ex.getClass().getSimpleName());
        }
    }
}
