package com.local.ytdown;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DownloadFormatSelectorTest {
    @Test
    public void everyFallbackRequiresARealVideoCodec() {
        for (int position = 0; position < 3; position++) {
            String selector = DownloadFormatSelector.forQualityPosition(position);
            assertTrue(selector.contains("bestvideo"));
            assertTrue(selector.endsWith("[vcodec!=none]"));
            assertFalse(selector.endsWith("/best"));
        }
    }

    @Test
    public void limitedQualitiesKeepTheirHeightLimits() {
        assertTrue(DownloadFormatSelector.forQualityPosition(1).contains("height<=1080"));
        assertTrue(DownloadFormatSelector.forQualityPosition(2).contains("height<=720"));
    }

    @Test
    public void outputNamesIncludeAnIndexForMultipleVideos() {
        String template = DownloadFormatSelector.outputTemplate(new java.io.File("downloads"));
        assertTrue(template.contains("%(id)s"));
        assertTrue(template.contains("%(autonumber)03d"));
    }

    @Test
    public void audioPrioritizesSeparateM4aAndRequiresAudioInMuxedFallback() {
        for (int quality = 0; quality < 3; quality++) {
            assertEquals("bestaudio[ext=m4a]/bestaudio/best[acodec!=none]",
                    DownloadFormatSelector.forMode(quality, true));
            assertEquals(DownloadFormatSelector.forQualityPosition(quality),
                    DownloadFormatSelector.forMode(quality, false));
        }
    }

    @Test
    public void audioOutputCannotOverwriteAnExistingVideoName() {
        java.io.File directory = new java.io.File("downloads");
        assertTrue(DownloadFormatSelector.outputTemplate(directory, true).endsWith("-audio.%(ext)s"));
        assertEquals(DownloadFormatSelector.outputTemplate(directory),
                DownloadFormatSelector.outputTemplate(directory, false));
    }

    @Test public void scopedStreamNamesSeparateFormatsWithoutChangingOtherDownloads() {
        java.io.File directory = new java.io.File("downloads");
        assertTrue(DownloadFormatSelector.outputTemplate(directory, false, true)
                .endsWith("-%(format_id).30B.%(ext)s"));
        assertEquals(DownloadFormatSelector.outputTemplate(directory, false),
                DownloadFormatSelector.outputTemplate(directory, false, false));
        assertEquals(DownloadFormatSelector.outputTemplate(directory, true),
                DownloadFormatSelector.outputTemplate(directory, true, true));
    }

    @Test public void scopedStreamSelectorPreservesQualityCapsAndCustomChoices() {
        assertEquals("best[ext=mp4][vcodec!=none]/best[vcodec!=none]",
                DownloadFormatSelector.forStreamVideo(DownloadFormatSelector.forQualityPosition(0)));
        assertTrue(DownloadFormatSelector.forStreamVideo(DownloadFormatSelector.forQualityPosition(1)).contains("height<=1080"));
        assertTrue(DownloadFormatSelector.forStreamVideo(DownloadFormatSelector.forQualityPosition(2)).contains("height<=720"));
        assertEquals("custom", DownloadFormatSelector.forStreamVideo("custom"));
    }

    @Test public void preferredContainerAndFallbackRespectQuality() {
        for (String ext : new String[]{"mp4", "webm", "mkv"}) {
            String format = DownloadFormatSelector.video(2, ext, false);
            assertEquals(ext, DownloadFormatSelector.extension(format));
            for (String selector : new String[]{format, DownloadFormatSelector.forStreamVideo(format)}) {
                assertTrue(selector.split("/")[0].contains("[ext=" + ext + "]"));
                for (String alternative : selector.split("/")) {
                    assertTrue(alternative.contains("[height<=720]"));
                }
                assertTrue(selector.endsWith("/best[height<=720][vcodec!=none]"));
            }
        }
        assertEquals("m4a", DownloadFormatSelector.extension(DownloadFormatSelector.forMode(1, true)));
    }
}
