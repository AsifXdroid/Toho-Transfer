package com.asif.phonetransfer;

/** Last known laptop path, shared between screens. Always re-checked before a transfer. */
public final class AppState {
    public static volatile Discovery.Found lastFound;
    public static volatile long lastFoundAtMs;

    private AppState() {}

    public static void remember(Discovery.Found f) {
        lastFound = f;
        lastFoundAtMs = System.currentTimeMillis();
    }
}
