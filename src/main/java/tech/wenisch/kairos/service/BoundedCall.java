package tech.wenisch.kairos.service;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs blocking JDK calls that have no timeout parameter (name lookups) with an upper time bound. */
final class BoundedCall {

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "kairos-bounded-call");
        thread.setDaemon(true);
        return thread;
    });

    private BoundedCall() {
    }

    static <T> T run(Callable<T> call, long timeoutMs) throws Exception {
        CompletableFuture<T> future = CompletableFuture.supplyAsync(() -> {
            try {
                return call.call();
            } catch (Exception ex) {
                throw new java.util.concurrent.CompletionException(ex);
            }
        }, EXECUTOR);
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new java.net.SocketTimeoutException("Timed out after " + timeoutMs + " ms");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() instanceof java.util.concurrent.CompletionException && ex.getCause().getCause() != null
                    ? ex.getCause().getCause() : ex.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw ex;
        }
    }
}
