package com.tv2v.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import org.json.JSONObject;

public class PlayerActivity extends Activity {
    private ExoPlayer player;
    private PlayerView view;
    private long position;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { store(); handler.postDelayed(this, 5000); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new PlayerView(this);
        setContentView(view);
        position = getIntent().getLongExtra("start", 0);
    }

    @Override protected void onStart() {
        super.onStart();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
                .setSeekBackIncrementMs(30000)
                .setSeekForwardIncrementMs(30000)
                .build();
        player.addListener(new Player.Listener() {
            @Override public void onPlayerError(PlaybackException e) {
                Toast.makeText(PlayerActivity.this, "Não foi possível tocar este item", Toast.LENGTH_LONG).show();
            }
        });
        view.setPlayer(player);
        player.setMediaItem(MediaItem.fromUri(getIntent().getStringExtra("url")));
        if (!getIntent().getBooleanExtra("live", false)) player.seekTo(position);
        player.prepare();
        player.play();
        handler.postDelayed(tick, 5000);
    }

    private void store() {
        if (player == null || getIntent().getBooleanExtra("live", false)) return;
        long d = player.getDuration();
        if (d <= 0 || player.getCurrentPosition() <= 0) return;
        position = player.getCurrentPosition();
        try {
            String json = new JSONObject().put("id", getIntent().getStringExtra("id"))
                    .put("t", position / 1000.0).put("d", d / 1000.0).toString();
            getSharedPreferences("p", MODE_PRIVATE).edit().putString("last", json).apply();
        } catch (Exception ignored) { }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e);
        return view.dispatchKeyEvent(e) || super.dispatchKeyEvent(e);
    }

    @Override protected void onStop() {
        super.onStop();
        handler.removeCallbacks(tick);
        store();
        player.release();
        player = null;
    }
}
