package com.asif.phonetransfer;

import android.app.Activity;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;

/**
 * Sound for the in-app players (v1.3.18, Asif: video playing, no audio).
 * Players previously set no audio attributes, never requested focus and
 * never checked tracks — so a movie whose audio codec the phone cannot
 * decode (AC3/DTS in MKV is the usual one) played silently with no error.
 * Now: media/movie attributes, full volume, audio focus, explicit audio
 * track selection, and a track check so silent playback can offer
 * "Open with another app" instead of pretending all is fine.
 */
final class PlayerAudio {
    private PlayerAudio() {}

    static AudioAttributes attributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
    }

    /** Call before prepareAsync. */
    static void configure(MediaPlayer mp) {
        try { mp.setAudioAttributes(attributes()); } catch (Exception ignored) {}
        try { mp.setVolume(1f, 1f); } catch (Exception ignored) {}
    }

    /** Request media audio focus; returns request to abandon later (or null). */
    static AudioFocusRequest requestFocus(Activity a,
            AudioManager.OnAudioFocusChangeListener listener) {
        try {
            AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return null;
            AudioFocusRequest req = new AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes())
                    .setOnAudioFocusChangeListener(listener)
                    .setWillPauseWhenDucked(true)
                    .build();
            am.requestAudioFocus(req);
            return req;
        } catch (Exception ignored) {
            return null;
        }
    }

    static void abandonFocus(Activity a, AudioFocusRequest req) {
        if (req == null) return;
        try {
            AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.abandonAudioFocusRequest(req);
        } catch (Exception ignored) {}
    }

    /**
     * After prepare: make sure an audio track is actually selected.
     * Returns true if a playable audio track exists, false if the file
     * has none the phone can play (unsupported codec or truly silent).
     */
    static boolean ensureAudioTrack(MediaPlayer mp) {
        try {
            MediaPlayer.TrackInfo[] tracks = mp.getTrackInfo();
            if (tracks == null) return false;
            int firstAudio = -1;
            for (int i = 0; i < tracks.length; i++) {
                if (tracks[i].getTrackType()
                        == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                    firstAudio = i;
                    break;
                }
            }
            if (firstAudio < 0) return false;
            int selected = mp.getSelectedTrack(
                    MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
            if (selected < 0) mp.selectTrack(firstAudio);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
