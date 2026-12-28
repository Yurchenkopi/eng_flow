package ru.yurch.engflow.mail;

import java.util.concurrent.TimeUnit;

/**
 * Only fixed phase names and elapsed time; never contains server responses or
 * credentials.
 */
final class ImapProgress {

    private final long started = System.nanoTime();
    private volatile Stage stage = new Stage("подготовка", started);
    private volatile boolean confirmed;

    private record Stage(String label, long started) {
    }

    void phase(String label) {
        stage = new Stage(label, System.nanoTime());
    }

    void confirm() {
        confirmed = true;
    }

    boolean confirmed() {
        return confirmed;
    }

    String detail() {
        Stage current = stage;
        long now = System.nanoTime();
        return " Этап: " + current.label() + " (" + TimeUnit.NANOSECONDS.toMillis(now - current.started()) / 1000
                + " с; всего " + TimeUnit.NANOSECONDS.toMillis(now - started) / 1000 + " с).";
    }
}
