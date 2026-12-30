package com.local.ytdown;

import org.junit.Test;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class AppCatalogTest {
    private final AppCatalog.Entry browser = new AppCatalog.Entry("com.sec.android.app.sbrowser", "Internet");
    private final AppCatalog.Entry audio = new AppCatalog.Entry("example.audio", "Audio");
    private final AppCatalog.Entry video = new AppCatalog.Entry("example.video", "Video");
    private final AppCatalog catalog = new AppCatalog(Arrays.asList(video, browser, audio), "ko", 100);

    @Test public void checkAndUncheckKeepPositionsUntilNextSnapshot() {
        Set<String> checked = new HashSet<>();
        checked.add(video.name());
        List<AppCatalog.Entry> visible = catalog.ordered(checked);
        assertEquals(Arrays.asList(video, audio, browser), visible);
        checked.add(browser.name());
        checked.remove(video.name());
        assertEquals(Arrays.asList(video, audio, browser), visible);
        assertEquals(Arrays.asList(browser, audio, video), catalog.ordered(checked));
        checked.add(audio.name());
        assertEquals(Arrays.asList(audio, browser, video), catalog.ordered(checked));
    }

    @Test public void cachedRowsRestoreSearchAliasesWithoutSelectionState() throws Exception {
        AppCatalog restored = AppCatalog.decode(catalog.encode());
        assertEquals(catalog.entries, restored.entries);
        assertTrue(restored.entries.get(1).index().contains("삼성인터넷"));
        assertTrue(restored.valid("ko", 101));
        assertFalse(restored.valid("en", 101));
        assertFalse(restored.valid("ko", 99));
        assertFalse(restored.valid("ko", 100 + 12 * 3600000L));
    }
}
