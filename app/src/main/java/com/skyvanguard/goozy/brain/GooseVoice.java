package com.skyvanguard.goozy.brain;

import android.content.Context;
import android.media.MediaPlayer;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class GooseVoice {
    private static final String TAG = "GooseVoice";
    private static final String FISH_API_KEY = "sk-fish-aiyZQmnIDOeQMQlKhtVDafveXXWzcIPue5ga63v9WrU";
    private static final String FISH_VOICE_ID = "692eb1e1023242219dc8caae8c56fb12";
    private static final float PITCH = 1.5f;
    private static final float SPEECH_RATE = 1.1f;
    private static final long MIN_SPONTANEOUS_INTERVAL_MS = 30_000L;
    private static final String UTTERANCE_ID = "goose";

    private final Context appContext;
    private final Locale locale;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TextToSpeech engine;
    private MediaPlayer mediaPlayer;
    private boolean isReady = false;
    private String pendingText = null;
    private long lastSpontaneousMs = Long.MIN_VALUE / 2;

    GooseVoice(Context context, String language) {
        this.appContext = context.getApplicationContext();
        this.locale = localeFor(language);
    }

    static Locale localeFor(String language) {
        String lower = language != null ? language.trim().toLowerCase(Locale.ROOT) : "";
        if (lower.startsWith("en")) return Locale.ENGLISH;
        if (lower.startsWith("port")) return new Locale("pt");
        return new Locale("es");
    }

    void speak(String text, boolean isUserInitiated) {
        String speakable = toSpeakable(text);
        if (speakable.isEmpty()) return;

        long now = SystemClock.elapsedRealtime();
        if (!isUserInitiated) {
            if (now - lastSpontaneousMs < MIN_SPONTANEOUS_INTERVAL_MS) return;
            lastSpontaneousMs = now;
        }

        if (FISH_API_KEY != null && !FISH_API_KEY.isEmpty()) {
            executor.execute(() -> speakWithFishAudio(speakable));
            return;
        }

        speakFallback(speakable);
    }

    private void speakWithFishAudio(String speakable) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://api.fish.audio/v1/tts");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization", "Bearer " + FISH_API_KEY);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("model", "speech-1.6");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setDoOutput(true);

            JSONObject body = new JSONObject();
            body.put("text", speakable);
            body.put("reference_id", FISH_VOICE_ID);
            body.put("format", "mp3");

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            if (conn.getResponseCode() == 200) {
                File tempMp3 = File.createTempFile("verity_", ".mp3", appContext.getCacheDir());
                try (InputStream is = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(tempMp3)) {
                    byte[] buf = new byte[4096];
                    int len;
                    while ((len = is.read(buf)) != -1) {
                        fos.write(buf, 0, len);
                    }
                }
                playAudioFile(tempMp3);
                return;
            } else {
                Log.w(TAG, "Fish Audio HTTP " + conn.getResponseCode());
            }
        } catch (Exception e) {
            Log.w(TAG, "Fallo Fish Audio, usando voz local", e);
        } finally {
            if (conn != null) conn.disconnect();
        }
        speakFallback(speakable);
    }

    private synchronized void playAudioFile(File file) {
        try {
            if (mediaPlayer != null) {
                try { mediaPlayer.stop(); } catch (Exception ignored) {}
                mediaPlayer.release();
                mediaPlayer = null;
            }
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(file.getAbsolutePath());
            mp.setOnCompletionListener(player -> {
                player.release();
                file.delete();
            });
            mp.setOnErrorListener((player, what, extra) -> {
                player.release();
                file.delete();
                return true;
            });
            mp.prepare();
            mp.start();
            mediaPlayer = mp;
        } catch (Exception e) {
            Log.w(TAG, "Error reproduciendo audio Verity", e);
            file.delete();
        }
    }

    private void speakFallback(String speakable) {
        if (engine == null) {
            pendingText = speakable;
            engine = new TextToSpeech(appContext, this::onInit);
            return;
        }
        if (!isReady) {
            pendingText = speakable;
            return;
        }
        engine.speak(speakable, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID);
    }

    private void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || engine == null) return;
        engine.setLanguage(locale);
        engine.setPitch(PITCH);
        engine.setSpeechRate(SPEECH_RATE);
        isReady = true;
        if (pendingText != null) {
            engine.speak(pendingText, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID);
            pendingText = null;
        }
    }

    void release() {
        executor.shutdownNow();
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
            mediaPlayer.release();
            mediaPlayer = null;
        }
        if (engine != null) {
            engine.stop();
            engine.shutdown();
            engine = null;
        }
        isReady = false;
        pendingText = null;
    }

    static String toSpeakable(String text) {
        if (text == null) return "";
        String result = text.replaceAll("\\*[^*]+\\*", " ")
                .replaceAll("[<>:;=-]?[()DPp3]+", " ")
                .replace("<3", " ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < result.length(); ) {
            int codePoint = result.codePointAt(i);
            if (Character.getType(codePoint) != Character.OTHER_SYMBOL
                    && Character.getType(codePoint) != Character.SURROGATE) {
                sb.appendCodePoint(codePoint);
            }
            i += Character.charCount(codePoint);
        }
        String clean = sb.toString().replaceAll("\\s+", " ").trim();
        for (int i = 0; i < clean.length(); i++) {
            if (Character.isLetterOrDigit(clean.charAt(i))) return clean;
        }
        return "";
    }
}


