package com.local.ytdown;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DownloadQueueTest {
    @Test
    public void httpsAssistDefaultsOffAndIsCapturedPerQueuedTask() {
        DownloadQueue queue = new DownloadQueue();
        DownloadQueue.Task assisted = new DownloadQueue.Task("https://www.pornhub.com/view_video.php?viewkey=a", "best", false, false, true);
        DownloadQueue.Task direct = new DownloadQueue.Task("https://youtu.be/example", "best");
        assertTrue(queue.offer(assisted, null));
        assertTrue(queue.offer(direct, null));
        assertTrue(queue.poll().httpsAssist);
        assertFalse(queue.poll().httpsAssist);
        assertFalse(new DownloadQueue.Task("url", "format", true, true).httpsAssist);
    }

    @Test
    public void tasksDefaultToVideoAndKeepTheirOwnAudioModeInQueue() {
        DownloadQueue queue = new DownloadQueue();
        DownloadQueue.Task audioAccount = new DownloadQueue.Task("https://x.com/account", "audio", true, true);
        DownloadQueue.Task video = new DownloadQueue.Task("https://youtu.be/video", "best");
        assertTrue(queue.offer(audioAccount, null));
        assertTrue(queue.offer(video, null));
        assertTrue(queue.poll().audioOnly);
        assertFalse(queue.poll().audioOnly);
        assertFalse(new DownloadQueue.Task("url", "format", true).audioOnly);
    }

    @Test
    public void accountUsesOneSlotAndKeepsCapturedFormatWithLaterSharedLinks() {
        DownloadQueue queue = new DownloadQueue();
        DownloadQueue.Task account = new DownloadQueue.Task("https://www.instagram.com/example/", "best", true);
        assertTrue(queue.offer(account, null));
        assertTrue(queue.offer(new DownloadQueue.Task("https://youtu.be/example", "720p"), null));
        assertEquals(2, queue.size());
        assertTrue(queue.snapshot().get(0).account);
        assertEquals(account, queue.poll());
        assertEquals("best", account.format);
        assertEquals("https://youtu.be/example", queue.poll().url);
    }

    @Test
    public void accountDuplicatesAndIndividualCancellationDoNotDropSharedLinks() {
        DownloadQueue queue = new DownloadQueue();
        DownloadQueue.Task account = new DownloadQueue.Task("https://x.com/example", "best", true);
        assertTrue(queue.offer(account, null));
        assertFalse(queue.offer(new DownloadQueue.Task(account.url, "other", true), null));
        assertTrue(queue.offer(new DownloadQueue.Task("https://youtu.be/example", "best"), null));
        assertTrue(queue.remove(account.url));
        assertEquals(1, queue.size());
        assertFalse(queue.poll().account);
    }

    @Test
    public void keepsFiftyPendingTasksInFifoOrderAndReusesFreedSlot() {
        DownloadQueue queue = new DownloadQueue();
        for (int i = 1; i <= 50; i++) {
            assertFalse(queue.isFull());
            assertTrue(queue.offer(new DownloadQueue.Task("https://x.com/status/" + i, "best"),
                    "https://x.com/status/active"));
        }

        assertTrue(queue.isFull());
        DownloadQueue.Task next = new DownloadQueue.Task("https://x.com/status/51", "best");
        assertFalse(queue.offer(next, null));
        assertEquals(50, queue.size());
        assertEquals("https://x.com/status/1", queue.poll().url);
        assertFalse(queue.isFull());
        assertTrue(queue.offer(next, null));
        assertTrue(queue.isFull());
        for (int i = 2; i <= 51; i++) {
            assertEquals("https://x.com/status/" + i, queue.poll().url);
        }
        assertEquals(0, queue.size());
    }

    @Test
    public void rejectsActiveAndQueuedDuplicates() {
        DownloadQueue queue = new DownloadQueue();
        DownloadQueue.Task task = new DownloadQueue.Task("https://x.com/status/1", "best");

        assertFalse(queue.offer(task, task.url));
        assertTrue(queue.offer(task, null));
        assertFalse(queue.offer(task, null));
    }

    @Test
    public void removesOnlySelectedPendingTask() {
        DownloadQueue queue = new DownloadQueue();
        queue.offer(new DownloadQueue.Task("https://example.com/1", "best"), null);
        queue.offer(new DownloadQueue.Task("https://example.com/2", "best"), null);
        assertTrue(queue.remove("https://example.com/1"));
        assertFalse(queue.remove("https://example.com/1"));
        assertEquals("https://example.com/2", queue.poll().url);
        assertEquals(0, queue.size());
    }

    @Test
    public void rejectsEquivalentNormalizedUrlsInQueueAndActiveDownload() {
        DownloadQueue queue = new DownloadQueue();
        assertFalse(queue.offer(
                new DownloadQueue.Task("https://www.youtube.com/watch?v=dQw4w9WgXcQ&feature=shared", "best"),
                "https://youtu.be/dQw4w9WgXcQ?si=abc"));
        assertTrue(queue.offer(
                new DownloadQueue.Task("https://twitter.com/Alice/status/12345/photo/1", "best"),
                null));
        assertTrue(queue.contains("https://x.com/i/status/12345"));
        assertFalse(queue.offer(
                new DownloadQueue.Task("https://x.com/alice/status/12345?s=20", "best"),
                null));
        assertTrue(queue.offer(
                new DownloadQueue.Task("https://www.instagram.com/reel/AbCd123/", "best"),
                null));
        assertFalse(queue.offer(
                new DownloadQueue.Task("https://instagram.com/p/AbCd123/", "best"),
                null));
    }
}
