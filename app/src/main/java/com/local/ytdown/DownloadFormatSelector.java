package com.local.ytdown;

import java.io.File;

final class DownloadFormatSelector {
    private DownloadFormatSelector() {
    }

    static String forQualityPosition(int position) {
        return video(position, "mp4", false);
    }

    static String video(int position, String ext, boolean stream) {
        String limit = position == 1 ? "[height<=1080]" : position == 2 ? "[height<=720]" : "";
        String combined = "best" + limit;
        String fallback = combined + "[vcodec!=none]";
        String preferred = combined + "[ext=" + ext + "][vcodec!=none]";
        if (stream) return preferred + "/" + fallback;
        String split = "bestvideo" + limit;
        if ("mkv".equals(ext)) {
            return preferred + "/" + split + "+bestaudio/" + fallback;
        }
        String audio = "webm".equals(ext) ? "webm" : "m4a";
        return split + "[ext=" + ext + "]+bestaudio[ext=" + audio + "]/"
                + preferred + "/" + split + "+bestaudio/" + fallback;
    }

    static String extension(String format) {
        if (forMode(0, true).equals(format)) return "m4a";
        if (format.contains("[ext=webm]")) return "webm";
        if (format.contains("[ext=mkv]")) return "mkv";
        return "mp4";
    }

    static String outputTemplate(File outputDirectory) {
        return outputTemplate(outputDirectory, false);
    }

    static String forMode(int position, boolean audioOnly) {
        return audioOnly ? "bestaudio[ext=m4a]/bestaudio/best[acodec!=none]"
                : forQualityPosition(position);
    }

    static String forStreamVideo(String selectedFormat) {
        for (int position = 0; position < 3; position++) {
            String ext = extension(selectedFormat);
            if (video(position, ext, false).equals(selectedFormat)) {
                return video(position, ext, true);
            }
        }
        return selectedFormat;
    }

    static String outputTemplate(File outputDirectory, boolean audioOnly) {
        return outputTemplate(outputDirectory, audioOnly, false);
    }

    static String outputTemplate(File outputDirectory, boolean audioOnly, boolean streamFormat) {
        return outputTemplate(outputDirectory, audioOnly, streamFormat, "");
    }

    static String outputTemplate(File outputDirectory, boolean audioOnly, boolean streamFormat,
                                 String copyPrefix) {
        return new File(outputDirectory,
                copyPrefix + "%(title).165B [%(id)s]-%(autonumber)03d"
                        + (audioOnly ? "-audio" : streamFormat ? "-%(format_id).30B" : "")
                        + ".%(ext)s").getAbsolutePath();
    }
}
