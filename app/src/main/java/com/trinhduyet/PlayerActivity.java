package com.trinhduyet;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * Trình phát video toàn màn hình, chỉ hiện video (không hiện trang web).
 * Dùng MediaPlayer của hệ thống nên không tốn thêm RAM cho thư viện ngoài.
 *
 * Cử chỉ: chạm 1 lần = ẩn/hiện nút; chạm đúp trái/phải = lùi/tiến 10 giây (chạm liên tiếp cộng dồn);
 * vuốt dọc nửa phải màn hình = âm lượng; nhấn giữ = tốc độ 2x, thả ra về tốc độ cũ.
 */
public class PlayerActivity extends Activity implements SurfaceHolder.Callback {

    static final String EXTRA_URL = "url";
    static final String EXTRA_REFERER = "referer";
    static final String EXTRA_UA = "ua";
    static final String EXTRA_COOKIE = "cookie";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_POS = "pos";

    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private static final float BOOST_SPEED = 2f;
    private static final int SKIP_MS = 10000;
    private static final int HIDE_MS = 3500;
    private static final int ACCENT = 0xFF8AB4F8;
    private static final int M_NONE = 0, M_VOLUME = 1, M_IGNORE = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());

    // nguồn phát
    private String url, referer, ua, cookie, title;
    private long startPos;

    // player
    private MediaPlayer mp;
    private boolean prepared, ended;
    private int videoW, videoH;
    private int pendingSeek = -1;
    private float speed = 1f;
    private boolean boost;
    private boolean landscape = true;

    // âm thanh
    private AudioManager audio;
    private int maxVol;

    // giao diện
    private FrameLayout root, controls;
    private LinearLayout speedPanel;
    private SurfaceView surface;
    private ProgressBar spinner;
    private SeekBar seek;
    private TextView titleView, curText, totalText, speedBtn, hud, flashL, flashR;
    private Icon playBtn;
    private boolean dragging;

    // cử chỉ
    private float downX, downY, volStart;
    private int lastVol, mode, tapCount;
    private boolean moved, longFired;
    private long lastTap;
    private int flashSum;
    private int slop;
    private int doubleMs;

    // ================================================================= vòng đời

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        url = in.getStringExtra(EXTRA_URL);
        if (url == null || url.isEmpty()) {
            finish();
            return;
        }
        referer = in.getStringExtra(EXTRA_REFERER);
        ua = in.getStringExtra(EXTRA_UA);
        cookie = in.getStringExtra(EXTRA_COOKIE);
        title = in.getStringExtra(EXTRA_TITLE);
        startPos = in.getLongExtra(EXTRA_POS, 0);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        slop = ViewConfiguration.get(this).getScaledTouchSlop();
        doubleMs = ViewConfiguration.getDoubleTapTimeout();
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        maxVol = Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);

        buildUi();
        hideSystemUi();
        // Xin quyền phát âm thanh: các trình phát khác (kể cả video trong trang) sẽ tạm dừng
        audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(ticker);
        pausePlayer();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (audio != null) audio.abandonAudioFocus(focusListener);
        if (mp != null) {
            try {
                mp.release();
            } catch (Exception ignored) {
                // đã giải phóng
            }
            mp = null;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    public void onBackPressed() {
        if (speedPanel != null && speedPanel.getVisibility() == View.VISIBLE) {
            speedPanel.setVisibility(View.GONE);
            return;
        }
        finish();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int change) {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        pausePlayer();
                    }
                }
            };

    // ================================================================= giao diện

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(10));
        return g;
    }

    private GradientDrawable scrim(boolean fromTop) {
        return new GradientDrawable(
                fromTop ? GradientDrawable.Orientation.TOP_BOTTOM
                        : GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xB0000000, 0x00000000});
    }

    private TextView label(int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sp);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // ---- video
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));

        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        root.addView(spinner, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));

        // ---- lớp bắt cử chỉ (nằm dưới các nút)
        View gesture = new View(this);
        gesture.setOnTouchListener(touchListener);
        root.addView(gesture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- nút điều khiển
        controls = new FrameLayout(this);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackground(scrim(true));
        top.setPadding(dp(8), dp(4), dp(8), dp(16));

        Icon close = new Icon(this, Icon.CLOSE);
        close.setContentDescription("Đóng");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        top.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));

        titleView = label(15, false);
        titleView.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setText(displayTitle());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(8);
        tlp.rightMargin = dp(8);
        top.addView(titleView, tlp);

        speedBtn = label(14, true);
        speedBtn.setText(speedLabel(speed));
        speedBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        speedBtn.setBackground(rounded(0x55FFFFFF));
        speedBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = speedPanel.getVisibility() != View.VISIBLE;
                speedPanel.setVisibility(show ? View.VISIBLE : View.GONE);
                ui.removeCallbacks(hideRun);
                if (!show) scheduleHide();
            }
        });
        top.addView(speedBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Icon rotate = new Icon(this, Icon.ROTATE);
        rotate.setContentDescription("Xoay màn hình");
        rotate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOrientation();
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(44), dp(44));
        rlp.leftMargin = dp(8);
        top.addView(rotate, rlp);

        controls.addView(top, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.CENTER);

        Icon back10 = new Icon(this, Icon.BACK10);
        back10.setContentDescription("Lùi 10 giây");
        back10.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skip(-SKIP_MS);
                scheduleHide();
            }
        });
        mid.addView(back10, new LinearLayout.LayoutParams(dp(56), dp(56)));

        playBtn = new Icon(this, Icon.PLAY);
        playBtn.setContentDescription("Phát / tạm dừng");
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(68), dp(68));
        plp.leftMargin = dp(24);
        plp.rightMargin = dp(24);
        mid.addView(playBtn, plp);

        Icon fwd10 = new Icon(this, Icon.FWD10);
        fwd10.setContentDescription("Tiến 10 giây");
        fwd10.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skip(SKIP_MS);
                scheduleHide();
            }
        });
        mid.addView(fwd10, new LinearLayout.LayoutParams(dp(56), dp(56)));
        controls.addView(mid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackground(scrim(false));
        bottom.setPadding(dp(12), dp(16), dp(12), dp(6));

        curText = label(12, false);
        curText.setText("00:00");
        bottom.addView(curText, new LinearLayout.LayoutParams(dp(52),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        seek = new SeekBar(this);
        seek.setMax(1);
        seek.setProgressTintList(ColorStateList.valueOf(ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(ACCENT));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        seek.setSecondaryProgressTintList(ColorStateList.valueOf(0x99FFFFFF));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser) curText.setText(fmt(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
                ui.removeCallbacks(hideRun);
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                if (prepared) seekTo(s.getProgress(), false);
                scheduleHide();
            }
        });
        bottom.addView(seek, new LinearLayout.LayoutParams(0, dp(36), 1f));

        totalText = label(12, false);
        totalText.setText("--:--");
        bottom.addView(totalText, new LinearLayout.LayoutParams(dp(52),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        controls.addView(bottom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));
        root.addView(controls, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- bảng chọn tốc độ
        speedPanel = new LinearLayout(this);
        speedPanel.setOrientation(LinearLayout.VERTICAL);
        speedPanel.setBackground(rounded(0xEE222222));
        speedPanel.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int k = 0; k < SPEEDS.length; k++) {
            final float s = SPEEDS[k];
            TextView t = label(15, false);
            t.setText(speedLabel(s));
            t.setPadding(dp(22), dp(7), dp(22), dp(7));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectSpeed(s);
                }
            });
            speedPanel.addView(t);
        }
        speedPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams splp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        splp.topMargin = dp(56);
        splp.rightMargin = dp(60);
        root.addView(speedPanel, splp);
        refreshSpeedPanel();

        // ---- thông báo nổi: âm lượng / 2x
        hud = label(16, true);
        hud.setPadding(dp(16), dp(8), dp(16), dp(8));
        hud.setBackground(rounded(0xCC000000));
        hud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hlp.topMargin = dp(28);
        root.addView(hud, hlp);

        // ---- thông báo chạm đúp +10s / -10s
        flashL = label(18, true);
        flashR = label(18, true);
        for (TextView f : new TextView[]{flashL, flashR}) {
            f.setPadding(dp(16), dp(10), dp(16), dp(10));
            f.setBackground(rounded(0xCC000000));
            f.setVisibility(View.GONE);
        }
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        llp.leftMargin = dp(64);
        root.addView(flashL, llp);
        FrameLayout.LayoutParams rlp2 = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        rlp2.rightMargin = dp(64);
        root.addView(flashR, rlp2);

        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or2, int ob) {
                fitVideo();
            }
        });

        setContentView(root);
    }

    private String displayTitle() {
        if (title != null && !title.trim().isEmpty()) return title.trim();
        Uri u = Uri.parse(url);
        return u.getHost() == null ? "Video" : u.getHost();
    }

    private static String speedLabel(float s) {
        return (s == (int) s ? String.valueOf((int) s) : String.valueOf(s)) + "x";
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.US, "%02d:%02d", m, sec);
    }

    /** Co video vừa khít màn hình (giữ tỉ lệ), căn giữa. */
    private void fitVideo() {
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0 || videoW == 0 || videoH == 0) return;
        float sc = Math.min((float) w / videoW, (float) h / videoH);
        int vw = Math.round(videoW * sc), vh = Math.round(videoH * sc);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width != vw || lp.height != vh) {
            lp.width = vw;
            lp.height = vh;
            lp.gravity = Gravity.CENTER;
            surface.setLayoutParams(lp);
        }
    }

    private void toggleOrientation() {
        landscape = !landscape;
        setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        scheduleHide();
    }

    // ================================================================= hiện/ẩn nút

    private final Runnable hideRun = new Runnable() {
        @Override
        public void run() {
            if (isPlayingSafe() && !dragging) hideControls();
        }
    };

    private final Runnable singleTap = new Runnable() {
        @Override
        public void run() {
            if (controls.getVisibility() == View.VISIBLE) hideControls();
            else showControls();
        }
    };

    private void showControls() {
        controls.setVisibility(View.VISIBLE);
        updateProgress();
        scheduleHide();
    }

    private void hideControls() {
        controls.setVisibility(View.GONE);
        speedPanel.setVisibility(View.GONE);
    }

    private void scheduleHide() {
        ui.removeCallbacks(hideRun);
        if (isPlayingSafe() && !dragging && speedPanel.getVisibility() != View.VISIBLE) {
            ui.postDelayed(hideRun, HIDE_MS);
        }
    }

    // ================================================================= cử chỉ

    private final View.OnTouchListener touchListener = new View.OnTouchListener() {
        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    moved = false;
                    longFired = false;
                    mode = M_NONE;
                    volStart = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                    lastVol = Math.round(volStart);
                    ui.postDelayed(longRun, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    ui.removeCallbacks(longRun);
                    if (longFired) endBoost();
                    longFired = false;
                    moved = true;
                    mode = M_IGNORE;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moved && Math.hypot(e.getX() - downX, e.getY() - downY) > slop) {
                        moved = true;
                        ui.removeCallbacks(longRun);
                        if (!longFired) {
                            boolean right = downX > v.getWidth() / 2f;
                            boolean vertical = Math.abs(e.getY() - downY) > Math.abs(e.getX() - downX);
                            mode = (right && vertical) ? M_VOLUME : M_IGNORE;
                        }
                    }
                    if (mode == M_VOLUME) adjustVolume(e.getY(), v.getHeight());
                    return true;
                case MotionEvent.ACTION_UP:
                    ui.removeCallbacks(longRun);
                    if (longFired) {
                        endBoost();
                    } else if (!moved) {
                        onTap(downX, v.getWidth());
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    ui.removeCallbacks(longRun);
                    if (longFired) endBoost();
                    return true;
                default:
                    return true;
            }
        }
    };

    private final Runnable longRun = new Runnable() {
        @Override
        public void run() {
            longFired = true;
            if (prepared && isPlayingSafe()) {
                boost = true;
                applySpeed(BOOST_SPEED);
                showHud("2x  ▶▶", false);
            }
        }
    };

    private void endBoost() {
        if (boost) {
            boost = false;
            if (isPlayingSafe()) applySpeed(speed);
        }
        hud.setVisibility(View.GONE);
        ui.removeCallbacks(hudHide);
    }

    private void onTap(float x, int width) {
        if (speedPanel.getVisibility() == View.VISIBLE) {
            speedPanel.setVisibility(View.GONE);
            scheduleHide();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (tapCount > 0 && now - lastTap <= doubleMs) {
            // chạm thứ 2 trở đi trong chuỗi: tua, mỗi lần chạm thêm 10 giây
            tapCount++;
            ui.removeCallbacks(singleTap);
            skip(x < width / 2f ? -SKIP_MS : SKIP_MS);
        } else {
            tapCount = 1;
            ui.postDelayed(singleTap, doubleMs);
        }
        lastTap = now;
    }

    private void adjustVolume(float y, int height) {
        float frac = (downY - y) / (height * 0.7f);
        float v = Math.max(0f, Math.min(maxVol, volStart + frac * maxVol));
        int iv = Math.round(v);
        if (iv != lastVol) {
            lastVol = iv;
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, iv, 0);
            } catch (SecurityException ignored) {
                // một số ROM chặn đổi âm lượng khi đang ở chế độ không làm phiền
            }
        }
        showHud("Âm lượng " + (iv * 100 / maxVol) + "%", true);
    }

    private final Runnable hudHide = new Runnable() {
        @Override
        public void run() {
            hud.setVisibility(View.GONE);
        }
    };

    private void showHud(String s, boolean autoHide) {
        hud.setText(s);
        hud.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hudHide);
        if (autoHide) ui.postDelayed(hudHide, 900);
    }

    private final Runnable flashHide = new Runnable() {
        @Override
        public void run() {
            flashL.setVisibility(View.GONE);
            flashR.setVisibility(View.GONE);
            flashSum = 0;
        }
    };

    // ================================================================= điều khiển phát

    private boolean isPlayingSafe() {
        try {
            return mp != null && prepared && mp.isPlaying();
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private void togglePlay() {
        if (!prepared || mp == null) return;
        try {
            if (mp.isPlaying()) {
                mp.pause();
            } else {
                if (ended) {
                    ended = false;
                    mp.seekTo(0);
                }
                mp.start();
                if (speed != 1f) applySpeed(speed);
            }
        } catch (IllegalStateException ignored) {
            // player ở trạng thái không hợp lệ
        }
        updateProgress();
        showControls();
    }

    private void pausePlayer() {
        if (mp != null && prepared) {
            try {
                if (mp.isPlaying()) mp.pause();
            } catch (IllegalStateException ignored) {
                // đã giải phóng
            }
            updateProgress();
        }
    }

    /** Tua tương đối. Nhiều lần liên tiếp cộng dồn dù lần tua trước chưa xong. */
    private void skip(int delta) {
        if (!prepared || mp == null) return;
        int dur = mp.getDuration();
        int base = pendingSeek >= 0 ? pendingSeek : mp.getCurrentPosition();
        int max = dur > 0 ? dur : Integer.MAX_VALUE;
        seekTo(Math.max(0, Math.min(max, base + delta)), true);

        // hiện "+10 giây" / "-10 giây" ở phía tương ứng
        if ((flashSum > 0) != (delta > 0)) flashSum = 0;
        flashSum += delta;
        TextView on = delta > 0 ? flashR : flashL;
        TextView off = delta > 0 ? flashL : flashR;
        off.setVisibility(View.GONE);
        on.setText((flashSum > 0 ? "+" : "-") + Math.abs(flashSum) / 1000 + " giây");
        on.setVisibility(View.VISIBLE);
        ui.removeCallbacks(flashHide);
        ui.postDelayed(flashHide, 800);
    }

    private void seekTo(int ms, boolean exact) {
        if (mp == null || !prepared) return;
        pendingSeek = ms;
        ended = false;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                mp.seekTo(ms, exact ? MediaPlayer.SEEK_CLOSEST : MediaPlayer.SEEK_PREVIOUS_SYNC);
            } else {
                mp.seekTo(ms);
            }
        } catch (IllegalStateException ignored) {
            pendingSeek = -1;
        }
        seek.setProgress(ms);
        curText.setText(fmt(ms));
    }

    /** Đổi tốc độ phát. Chỉ gọi khi đang phát (gọi lúc tạm dừng có máy sẽ tự phát lại). */
    private void applySpeed(float s) {
        if (mp == null || !prepared) return;
        try {
            PlaybackParams pp = mp.getPlaybackParams();
            pp.setSpeed(s);
            mp.setPlaybackParams(pp);
        } catch (Exception ignored) {
            // máy/định dạng không hỗ trợ đổi tốc độ
        }
    }

    private void selectSpeed(float s) {
        speed = s;
        speedBtn.setText(speedLabel(s));
        if (isPlayingSafe() && !boost) applySpeed(s);
        speedPanel.setVisibility(View.GONE);
        refreshSpeedPanel();
        showHud("Tốc độ " + speedLabel(s), true);
        scheduleHide();
    }

    private void refreshSpeedPanel() {
        for (int k = 0; k < speedPanel.getChildCount(); k++) {
            TextView t = (TextView) speedPanel.getChildAt(k);
            boolean on = SPEEDS[k] == speed;
            t.setTextColor(on ? ACCENT : Color.WHITE);
            t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    // ================================================================= cập nhật tiến trình

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            ui.postDelayed(this, 500);
        }
    };

    private void updateProgress() {
        if (mp == null || !prepared) return;
        try {
            playBtn.setType(mp.isPlaying() ? Icon.PAUSE : Icon.PLAY);
            if (controls.getVisibility() == View.VISIBLE && !dragging) {
                int pos = pendingSeek >= 0 ? pendingSeek : mp.getCurrentPosition();
                seek.setProgress(pos);
                curText.setText(fmt(pos));
            }
        } catch (IllegalStateException ignored) {
            // đang giải phóng
        }
    }

    // ================================================================= MediaPlayer

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (mp == null) {
            initPlayer(holder);
        } else {
            try {
                mp.setDisplay(holder);
            } catch (Exception ignored) {
                // player đã hỏng
            }
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        // kích thước do fitVideo() quyết định
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (mp != null) {
            try {
                mp.setDisplay(null);
            } catch (Exception ignored) {
                // player đã hỏng
            }
        }
    }

    private void initPlayer(SurfaceHolder holder) {
        mp = new MediaPlayer();
        mp.setDisplay(holder);
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build());

        mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer p) {
                prepared = true;
                int dur = p.getDuration();
                seek.setMax(dur > 0 ? dur : 1);
                totalText.setText(dur > 0 ? fmt(dur) : "--:--");
                spinner.setVisibility(View.GONE);
                if (startPos > 1000 && dur > startPos + 3000) p.seekTo((int) startPos);
                p.start();
                if (speed != 1f) applySpeed(speed);
                showControls();
            }
        });
        mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
            @Override
            public void onVideoSizeChanged(MediaPlayer p, int w, int h) {
                videoW = w;
                videoH = h;
                fitVideo();
            }
        });
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer p) {
                ended = true;
                pendingSeek = -1;
                updateProgress();
                showControls();
            }
        });
        mp.setOnSeekCompleteListener(new MediaPlayer.OnSeekCompleteListener() {
            @Override
            public void onSeekComplete(MediaPlayer p) {
                pendingSeek = -1;
            }
        });
        mp.setOnBufferingUpdateListener(new MediaPlayer.OnBufferingUpdateListener() {
            @Override
            public void onBufferingUpdate(MediaPlayer p, int percent) {
                seek.setSecondaryProgress((int) ((long) seek.getMax() * percent / 100));
            }
        });
        mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            @Override
            public boolean onInfo(MediaPlayer p, int what, int extra) {
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    spinner.setVisibility(View.VISIBLE);
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END
                        || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    spinner.setVisibility(View.GONE);
                }
                return false;
            }
        });
        mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer p, int what, int extra) {
                showError(what, extra);
                return true;
            }
        });

        try {
            java.util.HashMap<String, String> hdr = new java.util.HashMap<>();
            if (ua != null && !ua.isEmpty()) hdr.put("User-Agent", ua);
            if (referer != null && !referer.isEmpty()) hdr.put("Referer", referer);
            if (cookie != null && !cookie.isEmpty()) hdr.put("Cookie", cookie);
            mp.setDataSource(this, Uri.parse(url), hdr);
            spinner.setVisibility(View.VISIBLE);
            mp.prepareAsync();
        } catch (Exception e) {
            showError(-1, 0);
        }
    }

    private void showError(int what, int extra) {
        spinner.setVisibility(View.GONE);
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setMessage("Không phát được video này (máy chủ chặn hoặc định dạng "
                        + "máy chưa hỗ trợ). Mã lỗi: " + what + "/" + extra)
                .setCancelable(false)
                .setPositiveButton("Đóng", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        finish();
                    }
                })
                .show();
    }

    // ================================================================= nút vẽ bằng code

    /** Nút biểu tượng tự vẽ, không phụ thuộc font hay file ảnh. */
    private static final class Icon extends View {
        static final int PLAY = 0, PAUSE = 1, BACK10 = 2, FWD10 = 3, ROTATE = 4, CLOSE = 5;

        private int type;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Icon(Context c, int type) {
            super(c);
            this.type = type;
            setClickable(true);
        }

        void setType(int t) {
            if (t != type) {
                type = t;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h), cx = w / 2f, cy = h / 2f;
            p.setColor(Color.WHITE);
            p.setAlpha(isPressed() ? 140 : 255);
            p.setStyle(Paint.Style.FILL);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(0);
            switch (type) {
                case PLAY: {
                    Path t = new Path();
                    t.moveTo(cx - s * 0.18f, cy - s * 0.28f);
                    t.lineTo(cx - s * 0.18f, cy + s * 0.28f);
                    t.lineTo(cx + s * 0.30f, cy);
                    t.close();
                    c.drawPath(t, p);
                    break;
                }
                case PAUSE: {
                    float r = s * 0.04f;
                    c.drawRoundRect(new RectF(cx - s * 0.22f, cy - s * 0.26f, cx - s * 0.06f,
                            cy + s * 0.26f), r, r, p);
                    c.drawRoundRect(new RectF(cx + s * 0.06f, cy - s * 0.26f, cx + s * 0.22f,
                            cy + s * 0.26f), r, r, p);
                    break;
                }
                case BACK10:
                    tri(c, cx - s * 0.20f, cy - s * 0.08f, s, -1);
                    tri(c, cx + s * 0.04f, cy - s * 0.08f, s, -1);
                    text(c, cx, cy + s * 0.36f, s);
                    break;
                case FWD10:
                    tri(c, cx + s * 0.20f, cy - s * 0.08f, s, 1);
                    tri(c, cx - s * 0.04f, cy - s * 0.08f, s, 1);
                    text(c, cx, cy + s * 0.36f, s);
                    break;
                case ROTATE: {
                    float r = s * 0.28f;
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(s * 0.07f);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -60, 270, false, p);
                    // mũi tên ở cuối cung (góc 210 độ), chiều kim đồng hồ
                    double th = Math.toRadians(210);
                    float px = cx + (float) (r * Math.cos(th));
                    float py = cy + (float) (r * Math.sin(th));
                    float tx = (float) -Math.sin(th), ty = (float) Math.cos(th);
                    float nx = -ty, ny = tx;
                    p.setStyle(Paint.Style.FILL);
                    p.setStrokeWidth(0);
                    Path a = new Path();
                    a.moveTo(px + tx * s * 0.12f, py + ty * s * 0.12f);
                    a.lineTo(px - tx * s * 0.02f + nx * s * 0.10f, py - ty * s * 0.02f + ny * s * 0.10f);
                    a.lineTo(px - tx * s * 0.02f - nx * s * 0.10f, py - ty * s * 0.02f - ny * s * 0.10f);
                    a.close();
                    c.drawPath(a, p);
                    c.drawRoundRect(new RectF(cx - s * 0.08f, cy - s * 0.13f, cx + s * 0.08f,
                            cy + s * 0.13f), s * 0.03f, s * 0.03f, p);
                    break;
                }
                case CLOSE: {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(s * 0.07f);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    c.drawLine(cx + s * 0.20f, cy, cx - s * 0.20f, cy, p);
                    c.drawLine(cx - s * 0.20f, cy, cx - s * 0.02f, cy - s * 0.18f, p);
                    c.drawLine(cx - s * 0.20f, cy, cx - s * 0.02f, cy + s * 0.18f, p);
                    break;
                }
                default:
                    break;
            }
        }

        /** Tam giác đặc; dir = +1 hướng sang phải, -1 hướng sang trái; tip là đỉnh nhọn. */
        private void tri(Canvas c, float tipX, float cy, float s, int dir) {
            float len = s * 0.20f, half = s * 0.17f;
            Path t = new Path();
            t.moveTo(tipX, cy);
            t.lineTo(tipX - dir * len, cy - half);
            t.lineTo(tipX - dir * len, cy + half);
            t.close();
            c.drawPath(t, p);
        }

        private void text(Canvas c, float x, float y, float s) {
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(s * 0.24f);
            c.drawText("10", x, y, p);
        }
    }
}
