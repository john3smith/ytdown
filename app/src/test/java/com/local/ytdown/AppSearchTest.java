package com.local.ytdown;

import org.junit.Test;
import static org.junit.Assert.*;

public class AppSearchTest {
    @Test public void samsungBrowserIsSearchableAcrossLocales() {
        String index = AppSearch.index("Internet", "com.sec.android.app.sbrowser");
        for (String query : new String[]{"삼성인터넷브라우저", "삼성 인터넷", "Samsung INTERNET", "sBrowser", "com.sec.android.app.sbrowser"}) {
            assertTrue(query, index.contains(AppSearch.key(query)));
        }
        assertTrue(AppSearch.index("Internet Beta", "com.sec.android.app.sbrowser.beta")
                .contains(AppSearch.key("삼성 인터넷 브라우저 베타")));
    }

    @Test public void doesNotAddSamsungAliasesToOtherApps() {
        String index = AppSearch.index("인터넷 브라우저", "example.sbrowser");
        assertTrue(index.contains(AppSearch.key("인터넷브라우저")));
        assertFalse(index.contains("삼성"));
    }
}
