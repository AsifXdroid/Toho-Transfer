package com.asif.phonetransfer;

import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/** One Send or Get batch, plus where the laptop is right now. */
public final class TransferJob {
    public enum Kind { SEND, GET }

    public final Kind kind;
    // Laptop endpoint snapshot (from discovery at tap time).
    public String host;
    public int port;
    public String fingerprint;
    public String token;
    public String helperId;

    /** Send destination folder on the laptop; "" = main PhoneTransfer folder. */
    public String destPath = "";
    /** User chose "Send anyway" for duplicates: place another copy. */
    public boolean forceDuplicate = false;
    public final List<MediaItem> sendItems = new ArrayList<>();
    public final List<HelperClient.RemoteFile> getItems = new ArrayList<>();

    public TransferJob(Kind kind) { this.kind = kind; }

    public int total() {
        return kind == Kind.SEND ? sendItems.size() : getItems.size();
    }

    /** A photo/video on the phone, from MediaStore. */
    public static final class MediaItem {
        public Uri uri;
        public String name;
        public long size;
        public long modifiedUnix;
        public boolean isVideo;
        public long durationMs; // videos only; 0 = unknown
    }

    public enum Outcome {
        /** Laptop confirmed the full file (hash verified at complete). */
        VERIFIED,
        /** Laptop already had this exact file (size+hash) — also confirmed. */
        DUPLICATE,
        FAILED,
        CANCELLED
    }

    public static final class Result {
        public String name;
        public String uriString;   // send only; for the optional delete offer
        public Outcome outcome;
        public String message;     // plain words, never raw exceptions/IPs
        /** unreachable|lost|full|pairing|file|other — drives the error sheet. */
        public String errorKind = "";
        /** Technical detail, only behind a quiet "Details" expand. */
        public String detail = "";

        public boolean confirmedOnLaptop() {
            return outcome == Outcome.VERIFIED || outcome == Outcome.DUPLICATE;
        }
    }

    public static final class Progress {
        public int index;          // 1-based current file
        public int total;
        public String currentName = "";
        public String phase = "";  // plain words: "Sending", "Preparing", ...
        public long bytesDone;
        public long bytesTotal;
        public Kind kind = Kind.SEND;
        public boolean paused = false;
        /** Files fully finished so far (for "Paused — 3 of 12 sent"). */
        public int completed = 0;

        public int percent() {
            if (bytesTotal <= 0) return 0;
            return (int) Math.min(100, bytesDone * 100 / bytesTotal);
        }

        public String plainLine() {
            return phase + " " + index + " of " + total
                    + (currentName.isEmpty() ? "" : "\n" + currentName)
                    + "\n" + Ui.humanSize(bytesDone) + " of " + Ui.humanSize(bytesTotal)
                    + "  (" + percent() + "%)";
        }
    }
}
