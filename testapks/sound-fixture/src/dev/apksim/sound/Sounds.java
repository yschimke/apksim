package dev.apksim.sound;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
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
import java.io.IOException;
import java.io.InputStream;

/**
 * Plays a steady tone through MediaPlayer in each format, and in each way of the player and of SoundPool, for
 * scripts/sound-check.py to hear: a button for each, and the `do` extra of an intent does the same. Each format's tone has a pitch of its own. What
 * the app sees goes to the log under the tag Sound.
 */
public class Sounds extends Activity {
  private static final String[] WAYS = {
    "wav", "mp3", "ogg", "opus", "m4a", "movie", "webm", "loop", "pause", "resume", "seek", "speed", "quiet", "stop", "next", "early",
    "seek-fast", "slow", "source", "source-twice", "beat", "late", "hole", "cut", "seek-end", "call",
    "effect", "effect-mp3", "effects-loop", "effects-pause", "effects-resume", "effects-stop", "fast", "effects-steal",
    "effects-beat", "effects-opus", "effects-mp4", "effects-hole"
  };

  private final Handler handler = new Handler();
  private TextView state;
  private MediaPlayer player;
  private volatile boolean slow;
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
      case "slow" -> {
        play(R.raw.wav, false, 1f);
        player.setPlaybackParams(new PlaybackParams().setSpeed(0.5f));
      }
      case "source" -> source(false);
      case "source-twice" -> source(true);
      case "beat" -> play(R.raw.beat, true, 1f);
      case "late" -> play(R.raw.late, false, 1f);
      case "hole" -> play(R.raw.hole, false, 1f);
      case "cut" -> play(R.raw.cut, false, 1f);
      case "seek-end" -> {
        play(R.raw.late, false, 1f);  // silent where it begins, not where it ends
        handler.postDelayed(() -> player.seekTo(player.getDuration() - 100), 100);
      }
      case "call" -> call();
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
      case "effects-beat" -> effect(R.raw.beat, -1, 1f);
      case "effects-opus" -> effect(R.raw.beat_opus, -1, 1f);
      case "effects-mp4" -> effect(R.raw.beat_mp4, -1, 1f);
      case "effects-hole" -> effect(R.raw.hole, 0, 1f);
      case "effects-steal" -> steal();
      case "effects-pause" -> pool.autoPause();
      case "effects-resume" -> pool.autoResume();
      case "effects-stop" -> pool.stop(stream);
      default -> say("unknown: " + way);
    }
  }

  private void play(int res, boolean loop, float volume) {
    if (player != null) player.release();
    player = MediaPlayer.create(this, res);
    if (player == null) {
      say("MediaPlayer.create gave null");
      return;
    }
    say("playing " + player.getDuration() + " ms");
    player.setLooping(loop);
    player.setVolume(volume, volume);
    long start = SystemClock.elapsedRealtime();
    player.setOnCompletionListener(p -> say("completed after " + (SystemClock.elapsedRealtime() - start) + " ms, at " + p.getCurrentPosition() + " of " + p.getDuration()));
    player.start();
    handler.postDelayed(() -> {
      if (player != null && player.isPlaying()) Log.i("Sound", "position after 500 ms: " + player.getCurrentPosition());
    }, 500);
  }

  /** On the stream of a phone call, whose volume is turned down. */
  private void call() {
    if (player != null) player.release();
    AudioManager volumes = getSystemService(AudioManager.class);
    volumes.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 1, 0);
    player = new MediaPlayer();
    player.setAudioStreamType(AudioManager.STREAM_VOICE_CALL);
    try (AssetFileDescriptor fd = getResources().openRawResourceFd(R.raw.wav)) {
      player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
      player.prepare();
    } catch (IOException e) {
      say("" + e);
    }
    player.start();
  }

  /** Loads a sound, and plays it once the pool says that it is there. */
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
    } catch (IOException e) {
      say("" + e);
    }
  }

  /** One stream: a sound of a lower priority is refused, one of the same takes the place of the first, and is unloaded as it plays. */
  private void steal() {
    if (pool != null) pool.release();
    pool = new SoundPool.Builder().setMaxStreams(1).build();
    int[] ids = new int[2];
    pool.setOnLoadCompleteListener((p, id, status) -> {
      if (id != ids[1]) return;  // loaded in order
      int first = p.play(ids[0], 1f, 1f, 1, 0, 1f), refused = p.play(ids[1], 1f, 1f, 0, 0, 1f);
      handler.postDelayed(() -> say("steal: first " + (first != 0) + ", refused " + (refused == 0) + ", second "
          + (p.play(ids[1], 1f, 1f, 1, 0, 1f) != 0) + ", unloaded " + p.unload(ids[1])), 1000);
    });
    ids[0] = pool.load(this, R.raw.mp3, 1);
    ids[1] = pool.load(this, R.raw.effect_ogg, 1);
  }

  /** The app's own reader; [twice] is one so slow that a pause and a start come while it reads. */
  private void source(boolean twice) {
    if (player != null) player.release();
    slow = false;
    player = new MediaPlayer();
    try (InputStream in = getResources().openRawResource(R.raw.aac)) {
      byte[] all = in.readAllBytes();
      player.setDataSource(new MediaDataSource() {
        private int inside, most;
        @Override public long getSize() { return all.length; }
        @Override public void close() {}
        @Override
        public int readAt(long position, byte[] buffer, int offset, int size) {
          if (slow) {
            synchronized (this) {
              most = Math.max(most, ++inside);
            }
            SystemClock.sleep(150);
            synchronized (this) {
              inside--;
            }
            say("readers " + most);
          }
          if (position >= all.length) return -1;
          int n = (int) Math.min(size, all.length - position);
          System.arraycopy(all, (int) position, buffer, offset, n);
          return n;
        }
      });
    } catch (IOException e) {
      say("" + e);
    }
    player.setOnPreparedListener(p -> {
      slow = twice;
      p.start();
      if (!twice) return;
      handler.postDelayed(p::pause, 50);
      handler.postDelayed(p::start, 60);
    });
    player.prepareAsync();
  }

  /** A speed set before the player is prepared, which it keeps. */
  private void early() {
    if (player != null) player.release();
    player = new MediaPlayer();
    try (AssetFileDescriptor fd = getResources().openRawResourceFd(R.raw.mp3)) {
      player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
      player.setPlaybackParams(new PlaybackParams().setSpeed(1.5f));
      player.prepare();
    } catch (IOException e) {
      say("" + e);
    }
    player.setOnSeekCompleteListener(p -> say("at " + p.getCurrentPosition()));
    player.start();
  }
}
