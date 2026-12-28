package dev.apksim.sound;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.PlaybackParams;
import android.media.SoundPool;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Arrays;

/**
 * Plays a steady tone in each of the ways the framework has, for scripts/sound-check.py to hear: a button for each, and
 * the `do` extra of an intent does the same. Each way's tone has a pitch of its own. What the app sees goes to the log
 * under the tag Sound.
 */
public class Sounds extends Activity {
  private static final String[] WAYS = {
    "track", "wav", "mp3", "ogg", "opus", "m4a", "movie", "loop", "pause", "resume", "seek", "speed", "quiet", "stop", "next", "webm", "early", "seek-fast", "effect", "effect-mp3",
    "effects-loop", "effects-pause", "effects-resume", "effects-stop", "fast", "record"
  };

  private final Handler handler = new Handler();
  private TextView state;
  private MediaPlayer player;
  private SoundPool pool;
  private int stream;

  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    LinearLayout column = new LinearLayout(this);
    column.setOrientation(LinearLayout.VERTICAL);
    state = new TextView(this);
    state.setText("Now: nothing");
    column.addView(state);
    LinearLayout row = null;
    for (String way : WAYS) {
      if (row == null || row.getChildCount() == 2) {  // all of them on a phone's screen: `tap-text` does not scroll
        row = new LinearLayout(this);
        column.addView(row);
      }
      Button b = new Button(this);
      b.setText(way);
      b.setOnClickListener(v -> act(way));
      row.addView(b);
    }
    ScrollView scroll = new ScrollView(this);
    scroll.addView(column);
    setContentView(scroll);
    onNewIntent(getIntent());
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    String way = intent.getStringExtra("do");
    if (way != null) act(way);
  }

  private void say(String text) {
    Log.i("Sound", text);
    runOnUiThread(() -> state.setText("Now: " + text));
  }

  private void act(String way) {
    say(way);
    switch (way) {
      case "track" -> new Thread(this::track, "tone").start();
      case "wav" -> play(R.raw.wav, false, 1f);
      case "mp3" -> play(R.raw.mp3, false, 1f);
      case "ogg" -> play(R.raw.vorbis, false, 1f);
      case "opus" -> play(R.raw.opus, false, 1f);
      case "m4a" -> play(R.raw.aac, false, 1f);
      case "movie" -> play(R.raw.movie, false, 1f);
      case "loop" -> play(R.raw.short_wav, true, 1f);
      case "quiet" -> play(R.raw.wav, false, 0.1f);
      case "pause" -> player.pause();
      case "resume" -> player.start();
      case "seek" -> player.seekTo(1500);
      case "speed" -> player.setPlaybackParams(new PlaybackParams().setSpeed(2f));
      case "webm" -> play(R.raw.webm, false, 1f);
      case "early" -> early();
      case "seek-fast" -> {
        player.pause();
        player.seekTo(2000);
        player.start();
      }
      case "stop" -> {
        player.release();
        player = null;
      }
      case "next" -> {
        MediaPlayer first = MediaPlayer.create(this, R.raw.short_wav);
        MediaPlayer second = MediaPlayer.create(this, R.raw.mp3);
        first.setNextMediaPlayer(second);
        first.setOnCompletionListener(p -> say("first completed, second playing=" + second.isPlaying()));
        first.start();
      }
      case "effect" -> effect(R.raw.effect_ogg, 0, 1f);
      case "effect-mp3" -> effect(R.raw.mp3, 0, 1f);
      case "effects-loop" -> effect(R.raw.effect_ogg, -1, 1f);
      case "fast" -> effect(R.raw.effect_ogg, 0, 2f);
      case "effects-pause" -> pool.autoPause();
      case "effects-resume" -> pool.autoResume();
      case "effects-stop" -> pool.stop(stream);
      case "record" -> record();
      default -> say("unknown: " + way);
    }
  }

  /** 2 s of 440 Hz. */
  private void track() {
    int rate = 44100;
    AudioTrack t = new AudioTrack.Builder()
        .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT))
        .build();
    t.play();
    short[] tone = new short[rate * 2];
    for (int i = 0; i < tone.length; i++) tone[i] = (short) (12000 * Math.sin(2 * Math.PI * 440 * i / rate));
    long start = SystemClock.elapsedRealtime();
    t.write(tone, 0, tone.length);
    say("track wrote in " + (SystemClock.elapsedRealtime() - start) + " ms");
    t.stop();
    t.release();
  }

  private void play(int res, boolean loop, float volume) {
    if (player != null) player.release();
    player = MediaPlayer.create(this, res);
    if (player == null) {
      say("MediaPlayer.create gave null");
      return;
    }
    PlaybackParams params = player.getPlaybackParams();
    say("playing " + player.getDuration() + " ms, speed " + (params == null ? "none" : params.getSpeed()));
    player.setLooping(loop);
    player.setVolume(volume, volume);
    long start = SystemClock.elapsedRealtime();
    player.setOnCompletionListener(p -> say("completed after " + (SystemClock.elapsedRealtime() - start) + " ms"));
    player.start();
    handler.postDelayed(() -> {
      if (player != null && player.isPlaying()) Log.i("Sound", "position after 500 ms: " + player.getCurrentPosition());
    }, 500);
  }

  /** A speed set before the player is prepared, which it keeps. */
  private void early() {
    if (player != null) player.release();
    player = new MediaPlayer();
    try (AssetFileDescriptor fd = getResources().openRawResourceFd(R.raw.mp3)) {
      player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
      player.setPlaybackParams(new PlaybackParams().setSpeed(1.5f));
      player.prepare();
    } catch (java.io.IOException e) {
      say("" + e);
    }
    player.setOnSeekCompleteListener(p -> say("at " + p.getCurrentPosition()));
    player.start();
  }

  private void effect(int res, int loops, float rate) {
    if (pool != null) pool.release();
    pool = new SoundPool.Builder().setMaxStreams(4)
        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()).build();
    pool.setOnLoadCompleteListener((p, id, status) -> {
      stream = p.play(id, 1f, 1f, 1, loops, rate);
      say("loaded " + id + " status " + status + ", stream " + stream);
    });
    try (AssetFileDescriptor fd = getResources().openRawResourceFd(res)) {
      pool.load(fd, 1);
    } catch (java.io.IOException e) {
      say("" + e);
    }
  }

  /** Hears a second of the microphone, and says how loud it was. */
  private void record() {
    requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, 1);
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
    new Thread(() -> {
      int rate = 16000;
      AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT, rate);
      if (r.getState() != AudioRecord.STATE_INITIALIZED) {
        say("no microphone");
        return;
      }
      r.startRecording();
      short[] heard = new short[rate * 3];
      int n = 0;
      while (n < heard.length) {
        int got = r.read(heard, n, heard.length - n);
        if (got <= 0) break;
        n += got;
      }
      r.stop();
      r.release();
      short[] last = Arrays.copyOfRange(heard, n - rate, n);
      int crossings = 0, peak = 0;
      for (int i = 1; i < last.length; i++) {
        if (last[i - 1] < 0 && last[i] >= 0) crossings++;
        peak = Math.max(peak, Math.abs(last[i]));
      }
      say("recorded " + n + " samples, last second " + crossings + " Hz, peak " + peak);
    }, "recorder").start();
  }
}
