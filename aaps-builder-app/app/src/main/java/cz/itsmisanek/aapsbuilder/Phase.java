package cz.itsmisanek.aapsbuilder;

/** Where the update of one app is. Saved on the phone, so it survives a restart. */
enum Phase {
    /** Nothing is going on. */
    IDLE,
    /** Waiting for the GitHub build (queued or running). */
    BUILDING,
    /** The build is done, the download waits for Wi-Fi ("Jen přes Wi-Fi"). */
    WAIT_WIFI,
    /** Downloading the build result. */
    DOWNLOADING,
    /** A checked APK is on the phone and waits to be installed. */
    READY,
    /** The build failed or did not finish in time. */
    BUILD_FAILED,
    /** The download failed; the build result may still be on GitHub. */
    DOWNLOAD_FAILED,
    /** The local file is missing, broken, or not right for this app. */
    BAD_FILE,
    /** The build finished, but its result is not on GitHub (any more). */
    NO_RESULT;

    boolean working() {
        return this == BUILDING || this == WAIT_WIFI || this == DOWNLOADING;
    }

    static Phase parse(String s) {
        try {
            return s == null ? IDLE : valueOf(s);
        } catch (IllegalArgumentException e) {
            return IDLE;
        }
    }
}
