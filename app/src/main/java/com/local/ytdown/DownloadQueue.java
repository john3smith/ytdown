package com.local.ytdown;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.ArrayList;
import java.util.List;

final class DownloadQueue {
    static final int MAX_PENDING = 10;

    static final class Task {
        final String url;
        final String format;
        final boolean account;
        final boolean audioOnly;
        final boolean httpsAssist;
        final String copyPrefix;

        Task(String url, String format) {
            this(url, format, false);
        }

        Task(String url, String format, boolean account) {
            this(url, format, account, false);
        }

        Task(String url, String format, boolean account, boolean audioOnly) {
            this(url, format, account, audioOnly, false);
        }

        Task(String url, String format, boolean account, boolean audioOnly, boolean httpsAssist) {
            this(url, format, account, audioOnly, httpsAssist, false);
        }

        Task(String url, String format, boolean account, boolean audioOnly, boolean httpsAssist,
             boolean saveCopy) {
            copyPrefix = saveCopy && !account ? "copy-" + System.currentTimeMillis() + "-" : "";
            this.url = url;
            this.format = format;
            this.account = account;
            this.audioOnly = audioOnly;
            this.httpsAssist = httpsAssist;
        }
    }

    private final Deque<Task> pending = new ArrayDeque<>();

    boolean offer(Task task, String activeUrl) {
        if (sameUrl(task.url, activeUrl) || contains(task.url) || pending.size() >= MAX_PENDING) {
            return false;
        }
        pending.addLast(task);
        return true;
    }

    Task poll() {
        return pending.pollFirst();
    }

    List<Task> snapshot() {
        return new ArrayList<>(pending);
    }

    boolean remove(String url) {
        return pending.removeIf(task -> task.url.equals(url) || sameUrl(task.url, url));
    }

    int size() {
        return pending.size();
    }

    boolean isFull() {
        return pending.size() >= MAX_PENDING;
    }

    boolean contains(String url) {
        for (Task task : pending) {
            if (sameUrl(task.url, url)) {
                return true;
            }
        }
        return false;
    }

    void clear() {
        pending.clear();
    }

    static boolean sameUrl(String left, String right) {
        if (left == null || right == null) return false;
        if (left.equals(right)) return true;
        return DownloadedMediaHistory.normalizeUrl(left)
                .equals(DownloadedMediaHistory.normalizeUrl(right));
    }
}
