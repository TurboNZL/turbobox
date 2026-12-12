package app.turbobox;

import android.content.Context;
import android.content.MutableContextWrapper;
import android.media.AudioDeviceInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.ProfileStore;
import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One embedded browser session (there are {@link Sessions#COUNT} slots): a pinned page in a WebView, a hang-up
 * timer, a mute that cannot be undone by the page, the phone microphone played into the page, and the
 * recording buffer. It owns the WebView so the page keeps running when the activity is stopped (screen off, app
 * in the background); {@link SessionService} keeps the process alive. All methods run on the main thread.
 *
 * Carried over from Tether's WebSession (the web-call half of that app); the differences are that there can be
 * two of these at once, that listeners are a list, and that a session can be driven by a workflow
 * ({@link #evalStep}) and recorded ({@link #startRecording}).
 */
final class Session {
    interface Listener {
        /** Countdown update; {@code remainingMs} is -1 when no timer is running. */
        default void onTimer(Session s, long remainingMs) {}

        /** A page was opened in this slot (a workflow may do it while a screen is showing others). */
        default void onOpened(Session s) {}

        /** The page was closed, by the timer, the Close button, the notification or a workflow. */
        default void onClosed(Session s, String reason) {}

        /** Mute changed, possibly from the notification rather than the screen. */
        default void onMuted(Session s, boolean muted) {}

        /** Live level (0..1 RMS) of the call's outgoing audio. */
        default void onLevel(Session s, float rms) {}

        /** What the page sees of this browser (for checking the desktop emulation). */
        default void onInfo(Session s, String text) {}

        /** Something the user should know, e.g. the chosen microphone could not be opened. */
        default void onNotice(Session s, String text) {}

        /** Record-and-play-back test: state is "recording", "playing", "done" or "error". */
        default void onLoopback(Session s, String state, float peak, String verdict, String message) {}

        /** The page was frozen or let go (Step away / Back). */
        default void onFrozen(Session s, boolean frozen) {}

        /** The page put the cursor in a text field (private display mode: the app asks for the text). */
        default void onField(Session s, String value, boolean multiline) {}

        /** The page's text field lost focus: the keyboard can go. */
        default void onFieldEnd(Session s) {}

        /** The page moved to a different display (its page size changed): the screen must show the new one. */
        default void onHostChanged(Session s) {}

        /** The recording buffer started or stopped. */
        default void onRecording(Session s, boolean on, String note) {}

        /** The page asked for full screen (a video's full-screen button): show {@code view} over everything. {@code null} = leave it. */
        default void onFullscreen(Session s, View view) {}

        /** The page went to another address, or the back / forward history changed. */
        default void onNavigation(Session s) {}

        /** The forced shape of the page's area changed. */
        default void onAspect(Session s) {}

        /** Something started or stopped playing on the page. */
        default void onMedia(Session s) {}
    }

    interface StepCallback {
        void done(boolean ok, String message);
    }

    final int slot;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private Context app;
    private WebView webView;
    private Pin pin;
    private boolean active;
    private String startHost = "";
    private final java.util.Set<String> allowedRoots = new java.util.HashSet<>();   // sites that may be given the microphone and camera
    private boolean muted;
    private float volume = 1f;        // 0..2, applied to the page's audio inside the page
    private String micKey = "";       // "" = the page's own capture; otherwise an input device, captured natively
    private boolean aec = true;
    private boolean cursorMode;      // the page is driven with a pointer, trackpad style
    private int pageWidth = 1280;    // the virtual screen width the page believes it has
    private float zoom = 1f;          // 0.5..3: the page's layout width is 1280 / zoom
    private float micGain = 1f;       // 0..3: gain on what the other person hears
    private final VirtualMic vmic = new VirtualMic();
    private boolean pageWantsMic;     // the page currently holds the virtual microphone
    private boolean pageLoaded;       // a real page has finished loading (not the blank page)
    private int muteMisses;           // consecutive checks the page did not answer
    private boolean muteWarned;       // one warning per page load, never a stream of them
    private boolean callMeter;
    private String script;            // assets/session.js, read once
    private long hangupAt;            // SystemClock.elapsedRealtime() deadline, 0 = no timer
    private Runnable hangupDone;      // what to tell when the timer ran out and closed the page
    private long notifiedMinutes = -1;
    private BufferRecorder recorder;
    private Window frameWindow;       // the visible activity's window, the recorder's picture source
    long awayAtWall;                  // when "Step away" was tapped (wall clock), 0 = not away
    boolean catchingUp;               // "Back" was tapped and the missed part is being replayed: still frozen
    private boolean frozen;           // the live page is frozen and silent on this phone; the recording goes on
    private boolean micAllowed = true;    // privacy: the page may use the microphone
    private boolean cameraAllowed;        // privacy: the page may use the camera
    private int viewCssWidth;         // the page's own area in CSS pixels, so a small window lays out right
    private float zoomMini;           // zoom while the Mini window is showing, 0 = as the normal one
    private int aspectMini = -1;      // shape while the Mini window is showing, -1 = as the normal one
    private boolean miniMode;         // the Mini (picture in picture) window is showing
    private int aspect;               // forced shape of the page's area, an index into Pin.ASPECTS (0 = fill)
    private boolean mediaPlaying;      // the page says something is playing
    private float fullscreenRatio;    // shape of the full-screen video, 0 = not known
    private View customView;          // the page's full-screen view while it is full screen
    private boolean fullscreenResume; // it was full screen when the screen went away: ask for full screen again when it is back
    private WebChromeClient.CustomViewCallback customCallback;
    private OffscreenHost pdisplay;   // private display mode: the page lives here for good, whatever the screen does
    private OffscreenHost keepHost;   // the page on a private display while no screen shows it and it is not recording
    private boolean keepHostFailed;
    private static int seqCounter;
    private int openedSeq;            // the order pages were opened in; the first one open is "A"
    private boolean mobile;           // the phone layout of sites instead of the desktop one
    private String mobileUa = "";
    private androidx.webkit.ScriptHandler startScript;
    private boolean wipeProfile;      // delete the profile's data when the page closes
    private String profileName;       // the incognito profile this WebView lives in, null for the shared one

    Session(int slot) {
        this.slot = slot;
    }

    // ---- listeners and state -------------------------------------------------------------------

    void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    boolean isActive() {
        return active;
    }

    Pin pin() {
        return pin;
    }

    String title() {
        return pin == null ? "Page" : pin.name;
    }

    /** "A | Name" while more than one page is open, just "Name" for a single page. */
    String label() {
        return Sessions.tag(this) + title();
    }

    /** A page a workflow borrowed a slot for because A and B were busy: it goes away when it closes. */
    boolean isTemporary() {
        return slot >= Sessions.PERMANENT;
    }

    /** The label with its state in brackets: "A | Name [muted] [recording] [hangs up in 42 min]". */
    String statusLine() {
        StringBuilder sb = new StringBuilder(label());
        if (isMuted()) sb.append(" [muted]");
        if (isRecording()) sb.append(" [recording]");
        long left = getRemainingMs();
        if (left >= 0) sb.append(" [hangs up in ").append(formatMinutes(left)).append(']');
        return sb.toString();
    }

    boolean isMuted() {
        return muted;
    }

    boolean isPageLoaded() {
        return pageLoaded;
    }

    float volume() {
        return volume;
    }

    float zoom() {
        return zoom;
    }

    int aspect() {
        return aspect;
    }

    float zoomMini() {
        return zoomMini;
    }

    int aspectMini() {
        return aspectMini;
    }

    /** The zoom in force right now (the Mini window can have its own). */
    float effectiveZoom() {
        return sizeLockOn() ? pin.wfZoom : zoom;
    }

    /** The virtual screen width in force: the page's own, or the workflow recording size while that is locked. */
    int effectivePageWidth() {
        return sizeLockOn() ? pin.wfPageWidth : pageWidth;
    }

    /** The forced shape in force right now (an index into Pin.ASPECTS; the Mini window can have its own). */
    int effectiveAspect() {
        return effectiveAspect(miniMode);
    }

    int effectiveAspect(boolean mini) {
        return sizeLockOn() ? pin.wfAspect : aspect;
    }

    // ---- size lock for workflow recordings -------------------------------------------------------------

    private boolean wfLock;          // a workflow is using the page (or its recording is still running)
    private boolean wfRunnerDone;    // the workflow's steps have all run; the lock stays while the recording or the timer goes on

    /** The page has a workflow recording size and a workflow is using it right now. */
    boolean sizeLockOn() {
        return wfLock && pin != null && pin.wfSize;
    }

    /** A workflow starts working on the page: its recording size (if the page has one) takes over until the workflow's recording ends. */
    void setWorkflowLock(boolean on) {
        wfRunnerDone = false;
        if (on == wfLock) return;
        wfLock = on;
        applyLock();
    }

    /** The workflow's steps are done: the size stays while its recording or its hang-up timer is still going. */
    void releaseWorkflowLock() {
        wfRunnerDone = true;
        if (wfLock && !isRecording() && getRemainingMs() < 0) {
            wfLock = false;
            applyLock();
        }
    }

    /** A setting of the workflow recording size changed: apply it if it is in force. */
    void refreshLock() {
        if (wfLock) applyLock();
    }

    /** Pixel size of the page's private display: the phone's screen in portrait, or the locked recording shape. */
    int[] displaySize() {
        android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int lo = Math.min(dm.widthPixels, dm.heightPixels), hi = Math.max(dm.widthPixels, dm.heightPixels);
        // A forced shape reshapes the display itself, not just a box around a portrait one (that showed a small 9:16 page with black all around).
        return DisplayShape.sizeFor(lo, hi, Pin.ASPECTS[effectiveAspect()]);
    }

    /** Gives the page the geometry that is in force now (normal or workflow recording size) and tells everything that depends on it. */
    private void applyLock() {
        if (app == null) return;
        js("__turbobox.setPageWidth(" + effectivePageWidth() + ")");
        js(String.format(Locale.US, "__turbobox.setZoom(%.3f)", effectiveZoom()));
        updateShape();
        OffscreenHost h = pdisplay;
        if (h != null) {
            viewCssWidth = Math.round(effectivePageWidth() / effectiveZoom());
            int[] sz = displaySize();
            h.setLocked(sizeLockOn());
            h.resize(sz[0], sz[1], 0);
        }
        refit();
        for (Listener l : listeners) l.onAspect(this);
    }

    /** The Mini window opened or closed: the page takes that mode's zoom and shape. */
    void setMiniMode(boolean on) {
        miniMode = on;   // the Mini window changes nothing about the page: only the picture of it is scaled
    }

    /** The Mini window's own shape (-1 = same as normal); kept with the pin. */
    void setAspectMini(int index) {
        aspectMini = Math.max(-1, Math.min(Pin.ASPECTS.length - 1, index));
        if (pin != null) {
            pin.aspectMini = aspectMini;
            PinStore.put(app, pin);
        }
        updateShape();
        for (Listener l : listeners) l.onAspect(this);
    }

    /** The Mini window's own zoom (0 = same as normal); kept with the pin. */
    void setZoomMini(float value) {
        zoomMini = value <= 0 ? 0f : Math.max(0.5f, Math.min(3f, value));
        if (pin != null) {
            pin.zoomMini = zoomMini;
            PinStore.put(app, pin);
        }
        if (miniMode) js(String.format(Locale.US, "__turbobox.setZoom(%.3f)", effectiveZoom()));
    }

    int openedSeq() {
        return openedSeq;
    }

    boolean isMobile() {
        return mobile;
    }

    /** Desktop sites (the default) or the phone layout; kept with the pin. The page is loaded again to take it. */
    void setMobile(boolean value) {
        mobile = value;
        if (pin != null) {
            pin.mobile = value;
            PinStore.put(app, pin);
        }
        if (webView == null) return;
        applyMode(webView.getSettings());
        registerStartScript(webView);
        if (active) reload();
    }

    static String chromeMajor(String ua) {
        Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(ua == null ? "" : ua);
        return m.find() ? m.group(1) : "120";
    }

    /** The user agent a page is sent: the phone's own (mobile) or a desktop Chrome on Linux. */
    static String uaString(boolean mobile, String mobileUa) {
        return mobile ? mobileUserAgent(mobileUa) : desktopUserAgent(mobileUa);
    }

    private void applyMode(WebSettings st) {
        st.setUserAgentString(uaString(mobile, mobileUa));
        applyClientHints(st, mobileUa, !mobile);
        st.setLoadWithOverviewMode(true);
    }

    /** (Re)registers the script that runs before the page's own scripts, with the layout mode it should assume. */
    private void registerStartScript(WebView wv) {
        if (wv == null || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        if (startScript != null) startScript.remove();
        startScript = WebViewCompat.addDocumentStartJavaScript(wv,
                (mobile ? "window.__tbMobile=true;\n" : "") + sessionScript(), Collections.singleton("*"));
    }

    /** Forces the page's area into a shape (an index into {@link Pin#ASPECTS}, 0 = fill the space); kept with the pin. */
    void setAspect(int index) {
        aspect = Math.max(0, Math.min(Pin.ASPECTS.length - 1, index));
        if (pin != null) {
            pin.aspect = aspect;
            PinStore.put(app, pin);
        }
        updateShape();
        reshapeDisplay();
        for (Listener l : listeners) l.onAspect(this);
    }

    /** The forced shape changed: the page's private display takes that shape (unless a workflow lock or the follow-the-window mode decides it). */
    private void reshapeDisplay() {
        OffscreenHost h = pdisplay;
        if (h == null || sizeLockOn() || Prefs.displayFollows(app)) {
            refit();
            return;
        }
        int[] sz = displaySize();
        h.resize(sz[0], sz[1], 0);
        refit();
    }

    /** Fits the page to the space it has now, from scratch (after the bar was hidden or shown, a split changed...). */
    void refit() {
        main.postDelayed(() -> js("__turbobox.refit()"), 250);
    }

    /** Tells the page the shape of its virtual screen (the forced aspect ratio, 0 = the phone's own). */
    void updateShape() {
        js(String.format(Locale.US, "__turbobox.setShape(%.4f)", Pin.ASPECTS[effectiveAspect()]));
    }

    // ---- history ---------------------------------------------------------------------------------

    boolean canGoBack() {
        return webView != null && active && webView.canGoBack();
    }

    boolean canGoForward() {
        return webView != null && active && webView.canGoForward();
    }

    void goBack() {
        if (canGoBack()) webView.goBack();
    }

    void goForward() {
        if (canGoForward()) webView.goForward();
    }

    // ---- full screen -----------------------------------------------------------------------------

    boolean isFullscreen() {
        return customView != null;
    }

    /** Is a video or audio element on the page playing (as the page reports it)? */
    boolean isMediaPlaying() {
        return mediaPlaying;
    }

    /** Play or pause the page's main video (the one playing, else the biggest on screen). */
    void mediaToggle() {
        js("__turbobox.mediaToggle()");
    }

    /** Jump the page's main video forward or back by this many seconds. */
    void mediaSeek(int seconds) {
        js("__turbobox.mediaSeek(" + seconds + ")");
    }

    /** Width over height of the video that is full screen (as the page reports it), 0 when not known. */
    float fullscreenRatio() {
        return customView != null ? fullscreenRatio : 0f;
    }

    /** Leaves the page's full-screen view (the Back key does this first). */
    void exitFullscreen() {
        if (customView == null) return;
        WebChromeClient.CustomViewCallback cb = customCallback;
        customView = null;
        customCallback = null;
        fullscreenRatio = 0f;
        for (Listener l : listeners) l.onFullscreen(this, null);
        if (cb != null) cb.onCustomViewHidden();
        // The page was laid out for the full-screen shape: make sure it takes its own size back, and check that it did.
        refit();
        layoutBad = 0;
        layoutStep = 0;
        scheduleLayoutCheck(900);
    }

    /** The shared WebView if it exists; never creates one. */
    WebView peekWebView() {
        return webView;
    }

    // ---- timer ---------------------------------------------------------------------------------

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!active || hangupAt == 0) return;
            // A real-time deadline, not a tick count, so a late tick cannot drift it.
            long left = hangupAt - SystemClock.elapsedRealtime();
            if (left <= 0) {
                Runnable done = hangupDone;
                hangupDone = null;
                requestClose("hang-up timer reached", done);
                return;
            }
            for (Listener l : listeners) l.onTimer(Session.this, left);
            long minutes = (left + 59_999) / 60_000;
            if (minutes != notifiedMinutes) {
                notifiedMinutes = minutes;
                SessionService.refresh();
            }
            main.postDelayed(this, 1000);
        }
    };

    /** Time left on the timer, or -1 when none is running. */
    long getRemainingMs() {
        return hangupAt == 0 ? -1 : Math.max(0, hangupAt - SystemClock.elapsedRealtime());
    }

    /** Hang up after {@code delayMs}; 0 or less turns the timer off. */
    void arm(long delayMs) {
        arm(delayMs, null);
    }

    /** Like {@link #arm(long)}; {@code whenDone} runs after the page was closed because the timer ran out (not when it is closed any other way). */
    void arm(long delayMs, Runnable whenDone) {
        main.removeCallbacks(tick);
        notifiedMinutes = -1;
        hangupDone = delayMs > 0 ? whenDone : null;
        if (delayMs <= 0 || !active) {
            hangupAt = 0;
            for (Listener l : listeners) l.onTimer(this, -1);
            SessionService.refresh();
            return;
        }
        hangupAt = SystemClock.elapsedRealtime() + delayMs;
        tick.run();
    }

    /** "42 min" or "1 h 05 min", rounded up to the minute. */
    static String formatMinutes(long ms) {
        long minutes = Math.max(1, (ms + 59_999) / 60_000);
        return minutes < 60 ? minutes + " min"
                : String.format(Locale.US, "%d h %02d min", minutes / 60, minutes % 60);
    }

    // ---- mute ----------------------------------------------------------------------------------

    private final Runnable muteCheck = new Runnable() {
        @Override
        public void run() {
            if (!active || !silenced()) return;
            checkMute();
            main.postDelayed(this, 3000);
        }
    };

    /**
     * Mutes or unmutes the outgoing audio only; the page, the call and the foreground service keep
     * running, so unmuting is instant.
     */
    void setMuted(boolean value) {
        muted = value;
        applyMute();                   // the native microphone path goes silent too, whatever the page does
        main.removeCallbacks(muteCheck);
        muteMisses = 0;
        muteWarned = false;
        if (silenced()) {
            checkMute();
            main.postDelayed(muteCheck, 3000);
        }
        for (Listener l : listeners) l.onMuted(this, value);
        SessionService.refresh();
    }

    /**
     * Asks the page whether the mute is real. The page answers straight away (this is not slowed down in the
     * background like page timers are). A leak is fixed at once and reported; a page that cannot be asked is
     * reported only if a real page is loaded, only after several misses in a row, and only once per page load.
     */
    private void checkMute() {
        if (webView == null || !active || !silenced()) return;
        webView.evaluateJavascript("window.__turbobox ? window.__turbobox.muteStatus() : null", value -> {
            if (!active || !silenced()) return;
            boolean answered = false;
            boolean silent = true;
            if (value != null && !value.equals("null")) {
                try {
                    silent = new JSONObject(value).optBoolean("silent", true);
                    answered = true;
                } catch (JSONException ignored) {
                    // Treated as no answer.
                }
            }
            if (answered) {
                muteMisses = 0;
                if (!silent) {
                    js("__turbobox.setMute(true)"); // lock it again
                    notice("MUTE LEAK FIXED - something tried to un-mute the microphone.");
                }
                return;
            }
            if (!pageLoaded) return; // no page, no call: nothing to vouch for
            if (++muteMisses >= 3 && !muteWarned) {
                muteWarned = true;
                notice("MUTE NOT CONFIRMED - the page is not answering. Close the page if you must be sure.");
            }
        });
    }

    // ---- privacy: what the page may use ---------------------------------------------------------

    boolean micAllowed() {
        return micAllowed;
    }

    boolean cameraAllowed() {
        return cameraAllowed;
    }

    /**
     * Microphone privacy. Off: the page is refused the microphone, and a call that already has it is cut at once
     * (the outgoing audio is locked silent, whatever the page does, and the native capture stops).
     */
    void setMicAllowed(boolean wanted) {
        boolean allowed = wanted && !Prefs.noMic(app);   // the app-wide switch beats the page's
        micAllowed = allowed;
        if (pin != null) {
            pin.allowMic = wanted;
            PinStore.put(app, pin);
        }
        applyMute();
        js("__turbobox.configure({micAllowed:" + allowed + "})");
        if (!allowed) stopCapture();
        else if (pageWantsMic) startCapture();
        notice(allowed ? "The page may use the microphone again." : "Microphone blocked for this page.");
    }

    /** Camera privacy. The page is only handed the camera when this is on (and Android's camera permission is granted). */
    void setCameraAllowed(boolean wanted) {
        boolean allowed = wanted && !Prefs.noCamera(app);
        cameraAllowed = allowed;
        if (pin != null) {
            pin.allowCamera = wanted;
            PinStore.put(app, pin);
        }
        js("__turbobox.configure({cameraAllowed:" + allowed + "})");
        notice(allowed ? "The page may ask for the camera." : "Camera blocked for this page. A page that already has it keeps it until the page reloads.");
    }

    /** The app-wide "no microphone / no camera" switches changed: apply them to this open page. */
    void refreshPrivacy() {
        if (!active || pin == null || app == null) return;
        boolean m = pin.allowMic && !Prefs.noMic(app);
        boolean c = pin.allowCamera && !Prefs.noCamera(app);
        if (m != micAllowed) {
            micAllowed = m;
            applyMute();
            js("__turbobox.configure({micAllowed:" + m + "})");
            if (!m) stopCapture();
            else if (pageWantsMic) startCapture();
        }
        if (c != cameraAllowed) {
            cameraAllowed = c;
            js("__turbobox.configure({cameraAllowed:" + c + "})");
        }
    }

    /** What the outgoing audio is locked to: muted by the user, or the microphone is blocked. */
    private boolean silenced() {
        return muted || !micAllowed;
    }

    private void applyMute() {
        vmic.setMuted(silenced());
        js("__turbobox.setMute(" + silenced() + ")");
    }

    // ---- freeze: stepping away ------------------------------------------------------------------

    boolean isFrozen() {
        return frozen;
    }

    /**
     * Frozen: this phone stops showing and playing the live page (the activity covers it with its last picture and
     * the page's own sound is switched off here), while the recording goes on taking the live picture and sound.
     */
    void setFrozen(boolean on) {
        if (frozen == on) return;
        frozen = on;
        js("__turbobox.setLocalMute(" + on + ")");
        for (Listener l : listeners) l.onFrozen(this, on);
    }

    // ---- audio settings ------------------------------------------------------------------------

    /** Microphone volume, 0..3: gain on what the other person hears (above 1 boosts a quiet mic). */
    void setMicGain(float gain) {
        micGain = Math.max(0f, Math.min(3f, gain));
        js(String.format(Locale.US, "__turbobox.setMicGain(%.3f)", micGain));
    }

    /**
     * Records {@code seconds} the way the call captures (including the mic volume), plays it back through
     * the page, and rates the level. Progress arrives in {@link Listener#onLoopback}.
     */
    void startLoopback(int seconds) {
        js("__turbobox.loopback(" + seconds + ")");
    }

    /** Turns the sound on for the page's own videos and audio when it started them muted. */
    void unmutePageMedia() {
        js("__turbobox.unmuteMedia()");
    }

    /** Gain on the page's audio, 0..2 (above 1 boosts it). */
    void setVolume(float gain) {
        volume = Math.max(0f, Math.min(2f, gain));
        Sessions.refreshVolumes();   // this page's boost changes what the others get
    }

    /**
     * What the page is actually given: its own setting, turned down when another open page is boosted above 100%, so the sum of
     * the pages leaves the speaker with headroom (two loud pages together clip and the sound breaks). The page's own setting
     * ({@link #volume()}) is never changed by this; the page that is boosted the most is not turned down.
     */
    float effectiveVolume() {
        float top = 1f;
        for (Session s : Sessions.active()) top = Math.max(top, s.volume);
        return top > 1f && volume < top ? volume / top : volume;
    }

    /** Sends {@link #effectiveVolume} to the page. */
    void pushVolume() {
        js(String.format(Locale.US, "__turbobox.setVolume(%.3f)", effectiveVolume()));
    }

    boolean cursorMode() {
        return cursorMode;
    }

    /** Cursor mode: one finger moves a pointer, a tap clicks where it is, two fingers scroll. Kept with the pin. */
    void setCursorMode(boolean on) {
        cursorMode = on;
        if (pin != null) {
            pin.cursorMode = on;
            PinStore.put(app, pin);
        }
        js("__turbobox.setCursorMode(" + on + ")");
    }

    int pageWidth() {
        return pageWidth;
    }

    /** The virtual screen width (CSS pixels) the page believes it has; separate from zoom, which works inside it. */
    void setPageWidth(int px) {
        pageWidth = Math.max(800, Math.min(3840, px));
        if (pin != null) {
            pin.pageWidth = pageWidth;
            PinStore.put(app, pin);
        }
        js("__turbobox.setPageWidth(" + effectivePageWidth() + ")");   // while a workflow's recording size is locked, that one stays
    }

    /** Page zoom, 0.5..3: lays the page out again at 1280 / zoom CSS pixels wide (not a magnifier). */
    void setZoom(float value) {
        zoom = Math.max(0.5f, Math.min(3f, value));
        js(String.format(Locale.US, "__turbobox.setZoom(%.3f)", effectiveZoom()));
    }

    /**
     * Choose the microphone: "" for the page's own capture, or a key from {@link Devices#key} to capture that
     * input natively and hand it to the page. Switches a live call without renegotiating.
     */
    void setMicChoice(String key) {
        micKey = key == null ? "" : key;
        js("__turbobox.configure({micLabel:" + JSONObject.quote(micLabel()) + "})");
        if (pageWantsMic) {
            stopCapture();
            startCapture();
        }
    }

    /** Echo cancellation and noise suppression on or off; switches the live capture. */
    void setProcessing(boolean on) {
        aec = on;
        js("__turbobox.setProcessing(" + on + ")");
        if (vmic.isRunning()) {
            stopCapture();
            startCapture();
        }
    }

    /** Stream the call's outgoing level to {@link Listener#onLevel}. */
    void setCallMeter(boolean on) {
        callMeter = on;
        js("__turbobox.setMeter(" + on + ")");
    }

    void requestInfo() {
        js("__turbobox.info()");
    }

    private void js(String code) {
        if (webView != null) webView.evaluateJavascript("window.__turbobox && " + code, null);
    }

    private void notice(String text) {
        for (Listener l : listeners) l.onNotice(this, text);
    }

    // ---- native microphone ---------------------------------------------------------------------

    /** The chosen input's name, which is also what the page lists as its microphone. */
    private String micLabel() {
        AudioDeviceInfo d = Devices.find(app, micKey);
        return d == null ? "" : Devices.describe(d);
    }

    private void startCapture() {
        if (vmic.isRunning() || !active) return;
        AudioDeviceInfo device = Devices.find(app, micKey);
        if (device == null) notice("The chosen microphone is not available now; using the system default input.");
        if (!micAllowed) return;
        vmic.setMuted(silenced());
        InputRoute.apply(app, device);
        vmic.start(device, aec, new VirtualMic.Listener() {
            @Override
            public void onNotice(String message) {
                notice(message);
            }

            @Override
            public void onFrame(String base64Pcm) {
                js("__turbobox.pcm('" + base64Pcm + "')");
            }

            @Override
            public void onError(String message) {
                notice("Microphone: " + message);
            }
        });
    }

    private void stopCapture() {
        vmic.stop();
    }

    /** Puts the Bluetooth route of this session's input back after another session closed and cleared it. */
    void reapplyRoute() {
        if (active && vmic.isRunning()) InputRoute.apply(app, Devices.find(app, micKey));
    }

    // ---- page ----------------------------------------------------------------------------------

    /** The shared WebView, created on first use. Attach it to a view with {@link #attach}. */
    WebView webView(Context context) {
        if (webView == null) {
            app = context.getApplicationContext();
            webView = createWebView();
        }
        return webView;
    }

    /** Point the WebView's dialogs and permission prompts at the visible activity. */
    void attach(Context activity) {
        if (webView != null && pdisplay == null) ((MutableContextWrapper) webView.getContext()).setBaseContext(activity);
    }

    /** Release the activity so a stopped or destroyed screen is not leaked. */
    void detach() {
        if (keepHost == null && pdisplay == null && webView != null && app != null) ((MutableContextWrapper) webView.getContext()).setBaseContext(app);
    }

    /** A page that stays running when no screen is showing it. */
    void keepRunning() {
        if (webView != null && active) {
            webView.onResume();
            webView.resumeTimers();
        }
    }

    /** The WebView profile name this page's cookies live in, or null for the shared store. */
    private String profileFor(Pin p) {
        if (p.incognito) {
            return p.wipeOnClose ? "tb_incognito_" + slot + "_" + openedSeq
                    : "tb_site_" + startHost.replaceAll("[^A-Za-z0-9]", "_");
        }
        return Profiles.webProfileName(p.profileId);
    }

    /** Deletes the sign-ins and storage of a removed profile. */
    static void deleteProfileData(String profileId) {
        String name = Profiles.webProfileName(profileId);
        if (name == null || !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return;
        try {
            androidx.webkit.Profile p = ProfileStore.getInstance().getProfile(name);
            if (p != null) {
                p.getCookieManager().removeAllCookies(null);
                p.getWebStorage().deleteAllData();
            }
            ProfileStore.getInstance().deleteProfile(name);
        } catch (RuntimeException ignored) {
            // In use by a page that is still open; the data was wiped above.
        }
    }

    String profileId() {
        return pin == null ? Profiles.DEFAULT : pin.profileId;
    }

    /** Throws the WebView away (an incognito page's, with everything it stored), so the next page starts in a fresh one. */
    private void discardWebView() {
        if (webView == null) return;
        leaveHost();
        leavePrivate();
        WebView old = webView;
        webView = null;
        startScript = null;
        if (old.getParent() instanceof ViewGroup) ((ViewGroup) old.getParent()).removeView(old);
        old.destroy();
        String name = profileName;
        profileName = null;
        if (name != null && wipeProfile) {
            try {
                androidx.webkit.Profile p = ProfileStore.getInstance().getProfile(name);
                if (p != null) {
                    p.getCookieManager().removeAllCookies(null);
                    p.getWebStorage().deleteAllData();
                }
                ProfileStore.getInstance().deleteProfile(name);
            } catch (RuntimeException ignored) {
                // Still in use; the data is wiped above and the empty profile is harmless.
            }
        }
    }

    /** Open the pinned page and keep it alive in the background until {@link #close}. */
    void open(Context context, Pin page) {
        app = context.getApplicationContext();
        pin = page;
        // An incognito page lives in a WebView of its own; so does the first normal page after one.
        startHost = Uri.parse(page.url).getHost() == null ? "" : Uri.parse(page.url).getHost();
        if (webView != null && (page.incognito || !java.util.Objects.equals(profileFor(page), profileName))) discardWebView();
        Devices.ensureMicChoice(app);
        micKey = Prefs.micKey(app);
        aec = Prefs.aec(app);
        micGain = Prefs.micGain(app);
        zoom = page.zoom;
        pageWidth = page.pageWidth;
        cursorMode = page.cursorMode;
        aspect = page.aspect;
        zoomMini = page.zoomMini;
        aspectMini = page.aspectMini;
        openedSeq = ++seqCounter;
        boolean modeChanged = mobile != page.mobile;
        mobile = page.mobile;
        if (modeChanged && webView != null) {
            applyMode(webView.getSettings());
            registerStartScript(webView);
        }
        volume = page.volume;
        micAllowed = page.allowMic && !Prefs.noMic(app);
        cameraAllowed = page.allowCamera && !Prefs.noCamera(app);
        frozen = false;
        catchingUp = false;
        WebView wv = webView(context);
        syncPrivateDisplay();
        if (wv.getWidth() == 0 && pdisplay == null) {
            // Started by a workflow with no screen showing it: give the page a screen-sized area to lay out in, or
            // every element would measure zero and nothing could be found or clicked. A real layout replaces it.
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            wv.layout(0, 0, dm.widthPixels, dm.heightPixels);
            viewCssWidth = Math.round(dm.widthPixels / dm.density);
        }
        Uri uri = Uri.parse(page.url);
        startHost = uri.getHost() == null ? "" : uri.getHost();
        allowedRoots.clear();
        allowSite(page.url);
        active = true;
        hangupAt = 0;
        muted = false;
        pageLoaded = false;
        SessionService.ensure(app);
        wv.loadUrl(page.url);
        keepRunning();
        layoutBad = 0;
        layoutStep = 0;
        scheduleLayoutCheck(8000);
        if (page.recordsOnOpen(Prefs.recordByDefault(app))) startRecording();
        // Started by a workflow with no screen open: host it. (Posted, because a tap on a tile has the screen attach its window
        // in this same call, and then there is nothing to host.)
        main.post(() -> {
            if (frameWindow == null) hostWithoutScreen();
        });
        Sessions.refreshVolumes();   // another page may now be the loudest (or this one is turned down by it)
        for (Listener l : listeners) l.onOpened(this);
    }

    /** Load the pinned address again (a workflow's "open" step). */
    void reload() {
        if (!active || webView == null || pin == null) return;
        pageLoaded = false;
        webView.loadUrl(pin.url);
    }

    /**
     * Leaves the page for a blank one whatever the page wants: a page can hold the navigation back with a "leave this page?" prompt
     * (a call page does) or an in-page dialog. The page's unload handlers are removed first, the prompt is accepted if one still
     * comes, and a page that is still there after a moment has its whole WebView thrown away.
     */
    private void forceBlank() {
        final WebView wv = webView;
        if (wv == null) return;
        try {
            wv.evaluateJavascript("(function(){try{window.onbeforeunload=null;window.onunload=null;window.onpagehide=null;"
                    + "var s=function(e){e.stopImmediatePropagation();};window.addEventListener('beforeunload',s,true);"
                    + "window.addEventListener('unload',s,true);window.addEventListener('pagehide',s,true);}catch(e){}})()", null);
        } catch (RuntimeException ignored) {
            // The view is going anyway.
        }
        wv.loadUrl("about:blank");
        wv.clearHistory();
        main.postDelayed(() -> {
            if (webView == wv && !active) {
                String u = wv.getUrl();
                if (u == null || !u.startsWith("about:blank")) discardWebView();   // still there: throw the view away
            }
        }, 1500);
    }

    private long lastRendererLoss;
    private int rendererLosses;

    /**
     * The browser's rendering process is gone: every page of the app loses it at once, so each session makes a new view and loads the
     * address it was on (sign-ins are cookies, so they stay). A page that keeps losing it is left blank with a notice rather than
     * reloaded in a loop.
     */
    private void recoverFromRendererLoss(WebView dead, boolean crashed) {
        if (dead != webView) return;   // an older view that was already replaced
        long now = System.currentTimeMillis();
        rendererLosses = now - lastRendererLoss < 60_000 ? rendererLosses + 1 : 1;
        lastRendererLoss = now;
        final String resume = currentUrl == null || currentUrl.isEmpty() || currentUrl.startsWith("about:") ? (pin == null ? "" : pin.url) : currentUrl;
        boolean wasRecording = isRecording();
        stopRecording();
        stopCapture();
        exitFullscreen();
        leaveHost();
        leavePrivate();
        webView = null;
        startScript = null;
        pageLoaded = false;
        if (dead.getParent() instanceof ViewGroup) ((ViewGroup) dead.getParent()).removeView(dead);
        try {
            dead.destroy();
        } catch (RuntimeException ignored) {
            // Already gone.
        }
        if (!active || app == null) return;
        if (rendererLosses > 3 || resume.isEmpty()) {
            notice("The browser engine keeps being stopped by Android (" + (crashed ? "it crashed" : "low memory") + "). Close other pages or apps, then open this page again.");
            return;
        }
        WebView wv = webView(app);
        syncPrivateDisplay();
        if (wv.getWidth() == 0 && pdisplay == null) {
            android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
            wv.layout(0, 0, dm.widthPixels, dm.heightPixels);
            viewCssWidth = Math.round(dm.widthPixels / dm.density);
        }
        wv.loadUrl(resume);
        keepRunning();
        if (wasRecording) startRecording();
        for (Listener l : listeners) l.onHostChanged(this);
        notice("Android stopped the browser engine (" + (crashed ? "it crashed" : "low memory") + "), so this page was loaded again where it was.");
    }

    // ---- keeping the page's viewport honest -------------------------------------------------------

    private int layoutBad;       // checks in a row that found the page's own idea of its size different from the view's
    private int layoutRepairs;   // how many times a stale size had to be put right (shown in the page info)
    private int layoutStep;      // which repair comes next
    private final Runnable layoutCheck = this::checkLayout;

    /** Looks at the page's size soon (after a full-screen video ends, a window change) and then now and again while it is open. */
    void scheduleLayoutCheck(long delayMs) {
        main.removeCallbacks(layoutCheck);
        if (active) main.postDelayed(layoutCheck, delayMs);
    }

    /**
     * A page can be left laying itself out for a size the view no longer has (seen after leaving a full-screen video: the page stays
     * the shape of the video). The page's viewport in device pixels is compared with the view's: when they differ twice in a row it is
     * put right, gently first (the page is told to lay out again), then by giving the view a one-moment size change, then by leaving
     * full screen in the page.
     */
    private void checkLayout() {
        main.removeCallbacks(layoutCheck);
        final WebView wv = webView;
        if (!active || wv == null) return;
        final int vw = wv.getWidth(), vh = wv.getHeight();
        if (vw <= 0 || vh <= 0 || customView != null || frozen) {
            scheduleLayoutCheck(4000);
            return;
        }
        wv.evaluateJavascript("(function(){var v=window.visualViewport,d=window.devicePixelRatio||1;return Math.round(window.innerWidth*d)+','"
                + "+Math.round(window.innerHeight*d)+','+(v?v.scale:1)+','+((document.fullscreenElement||document.webkitFullscreenElement)?1:0)})()", value -> {
            if (wv != webView || !active) return;
            boolean bad = false;
            try {
                String[] a = value.replace("\"", "").split(",");
                float pw = Float.parseFloat(a[0]), ph = Float.parseFloat(a[1]), scale = Float.parseFloat(a[2]);
                boolean inPageFull = a.length > 3 && a[3].equals("1");
                // A page that is pinch-zoomed in has a smaller visual viewport on purpose.
                bad = scale < 1.02f && (inPageFull ? customView == null : (Math.abs(pw - vw) > vw * 0.12f || Math.abs(ph - vh) > vh * 0.12f));
            } catch (RuntimeException e) {
                // The page gave no usable answer (it is loading): look again later.
            }
            if (!bad) {
                layoutBad = 0;
                layoutStep = 0;
                scheduleLayoutCheck(6000);
                return;
            }
            if (++layoutBad < 2) {
                scheduleLayoutCheck(1200);
                return;
            }
            layoutBad = 0;
            repairLayout(layoutStep++);
            scheduleLayoutCheck(layoutStep > 3 ? 60_000 : 1800);
        });
    }

    private void repairLayout(int step) {
        layoutRepairs++;
        switch (step) {
            case 0:
                js("window.dispatchEvent(new Event('resize'));window.__turbobox&&__turbobox.refit&&__turbobox.refit()");
                break;
            case 1:
                if (pdisplay != null) {
                    pdisplay.nudge();
                } else if (webView != null && webView.getLayoutParams() != null) {
                    final WebView wv = webView;
                    final int h = wv.getLayoutParams().height;
                    if (h > 4) {
                        wv.getLayoutParams().height = h - 2;
                        wv.requestLayout();
                        main.postDelayed(() -> {
                            if (wv.getLayoutParams() != null) wv.getLayoutParams().height = h;
                            wv.requestLayout();
                        }, 150);
                    }
                }
                js("window.__turbobox&&__turbobox.refit&&__turbobox.refit()");
                break;
            default:
                js("(document.fullscreenElement||document.webkitFullscreenElement)&&(document.exitFullscreen||document.webkitExitFullscreen).call(document)");
                break;
        }
    }

    /** Ends the call on this end by closing the page; the cookies (the login) are kept. */
    void close(String reason) {
        if (!active) return;
        active = false;
        main.removeCallbacks(layoutCheck);
        main.removeCallbacks(tick);
        hangupAt = 0;
        hangupDone = null;
        closingViaWorkflow = false;
        closeNow = null;
        if (timeoutClose != null) main.removeCallbacks(timeoutClose);
        wfLock = false;
        muted = false;
        vmic.setMuted(false);
        main.removeCallbacks(muteCheck);
        pageLoaded = false;
        pageWantsMic = false;
        awayAtWall = 0;
        catchingUp = false;
        frozen = false;
        exitFullscreen();
        leaveHost();
        leavePrivate();
        stopRecording();
        stopCapture();
        InputRoute.clear(app);
        for (Session other : Sessions.all()) if (other != this) other.reapplyRoute();
        Sessions.refreshVolumes();
        if (webView != null) {
            forceBlank();
            if (profileName != null && wipeProfile) main.post(this::discardWebView);   // everything an incognito page stored goes with it
        }
        for (Listener l : listeners) {
            l.onTimer(this, -1);
            l.onMuted(this, false);
            l.onClosed(this, reason);
        }
        SessionService.ensure(app);
    }

    private boolean closingViaWorkflow;
    private Runnable timeoutClose;
    private Runnable closeNow;   // ends the on-close wait and closes the page

    /**
     * Closes the page the way a person or a timer asks for it: when the page has a "When this page closes" workflow, that runs first
     * on the still-open page and the page is closed when it ends (or fails, or after a time limit); otherwise it closes at once.
     * {@code after} runs once the page is closed. Used for the Close button, the notification, the home screen and the hang-up timer;
     * removal, stopping the app and workflow steps call {@link #close} directly and never start the workflow.
     */
    void requestClose(String reason, Runnable after) {
        if (!active) return;
        final Pin closing = pin;
        final String id = closing == null ? null : closing.closeWorkflow;
        if (closingViaWorkflow || id == null || id.isEmpty() || Prefs.stopped(app) || !Prefs.workflowsOn(app)
                || WorkflowRunner.isRunning(id) || WorkflowStore.find(app, id) == null) {
            if (closingViaWorkflow) {
                // Asked again while the workflow still works: that means "close now".
                Runnable now = closeNow;
                if (now != null) now.run();
                return;
            }
            close(reason);
            if (after != null) after.run();
            return;
        }
        closingViaWorkflow = true;
        hangupAt = 0;   // a running timer must not close the page again while the workflow works
        main.removeCallbacks(tick);
        final boolean[] done = {false};
        final Runnable finish = () -> {
            if (done[0]) return;
            done[0] = true;
            closingViaWorkflow = false;
            closeNow = null;
            main.removeCallbacks(timeoutClose);
            if (active) close(reason);
            if (after != null) after.run();
        };
        closeNow = finish;
        timeoutClose = finish;
        main.postDelayed(finish, 3 * 60_000L);   // a stuck workflow cannot keep the page open for ever
        if (!WorkflowRunner.startForPage(app, id, closing.id, () -> main.post(finish))) {
            main.post(finish);
        }
    }

    void requestClose(String reason) {
        requestClose(reason, null);
    }

    // ---- workflows -----------------------------------------------------------------------------

    /**
     * Runs one workflow step on the page and reports whether it worked. The page answers straight away
     * (evaluateJavascript is not slowed down in the background like page timers are); the caller retries.
     */
    void evalStep(JSONObject step, StepCallback cb) {
        if (webView == null || !active) {
            cb.done(false, "the page is not open");
            return;
        }
        webView.evaluateJavascript("window.__turbobox ? window.__turbobox.step(" + step
                + ") : {ok:false,msg:'the page script is not ready yet'}", value -> {
            try {
                JSONObject o = new JSONObject(value);
                cb.done(o.optBoolean("ok"), o.optString("msg"));
            } catch (JSONException | NullPointerException e) {
                cb.done(false, "the page did not answer");
            }
        });
    }

    // ---- recording buffer ----------------------------------------------------------------------

    boolean isRecording() {
        return recorder != null && recorder.isRecording();
    }

    BufferRecorder recorder() {
        return recorder;
    }

    /** The visible activity's window, which is where the recorder takes its pictures from; null when none shows. */
    void setFrameWindow(Window w) {
        frameWindow = w;
        if (w == null && customView != null && app != null && Prefs.keepPlaying(app)) {
            // The page's full-screen view lives in the screen's window and stops playing when that window goes (screen off, another
            // app in front). The video goes back into the page, which is kept playing on a private display; full screen is offered
            // again when a screen shows the page.
            fullscreenResume = true;
            exitFullscreen();
        }
        if (recorder != null) recorder.setSource(w, webView);
        if (w != null) {
            leaveHost();
            if (fullscreenResume) {
                fullscreenResume = false;
                main.postDelayed(() -> js("__turbobox.reFullscreen()"), 700);
            }
        } else {
            hostWithoutScreen();
        }
    }

    /** Like {@link #setFrameWindow} but does not take the page off its private display (it is not on screen, just open). */
    void setFrameWindowQuietly(Window w) {
        frameWindow = w;
        if (recorder != null) recorder.setSource(w, webView);
    }

    boolean isHosted() {
        return keepHost != null || pdisplay != null;
    }

    // ---- staying visible with no screen ----------------------------------------------------------

    /**
     * No screen shows the page (the phone's screen is off, another app is in front, or a workflow opened it) and it is
     * not being recorded, which would host it already. Pages like YouTube stop their video when the browser says
     * nobody can see them, so the page is moved onto a private display of our own that is composited whatever the
     * physical screen does; nothing is drawn on the phone and nobody reads the pictures.
     */
    void hostWithoutScreen() {
        if (!active || pdisplay != null || keepHost != null || keepHostFailed || webView == null || app == null || isRecording()) return;
        if (!Prefs.keepPlaying(app)) return;
        android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int srcW = webView.getWidth() >= 16 ? webView.getWidth() : dm.widthPixels;
        int srcH = webView.getHeight() >= 16 ? webView.getHeight() : dm.heightPixels;
        // The same pixels and density as on the phone's screen, so the page sees no resize or density change when the
        // screen goes off (a change makes some sites relayout, or pause).
        OffscreenHost host = new OffscreenHost(app, "keep" + slot, webView, Math.max(16, srcW), Math.max(16, srcH), dm.densityDpi);
        if (host.start()) {
            host.drain();
            keepHost = host;
        } else {
            keepHostFailed = true;
            notice("The page cannot be kept visible with the screen off on this phone (" + host.error() + "), so a video may pause.");
        }
    }

    /** Tells the page its visibility setting again and hosts it (or not) after the setting changed. */
    void refreshVisibility() {
        js("__turbobox.configure({keepVisible:" + Prefs.keepPlaying(app) + "})");
        if (frameWindow == null) hostWithoutScreen();
    }

    /** The page's permanent private display (private display mode), or null. */
    OffscreenHost privateDisplay() {
        return pdisplay;
    }

    /** Creates (or removes, when the setting is off) the private display the page lives on. Screen-sized pixels in portrait, kept for good. */
    private void syncPrivateDisplay() {
        if (webView == null || app == null) return;
        if (!Prefs.privateDisplay(app)) {
            if (pdisplay != null) fillMode(false);
            leavePrivate();
            return;
        }
        if (pdisplay != null) return;
        leaveHost();
        android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int[] size = displaySize();
        OffscreenHost host = new OffscreenHost(app, "page" + slot, webView, size[0], size[1], dm.densityDpi);
        if (host.start()) {
            pdisplay = host;
            host.setLocked(sizeLockOn());
            viewCssWidth = Math.round(effectivePageWidth() / effectiveZoom());
            js("__turbobox.configure({privateDisplay:true})");
        } else {
            notice("The private display could not be made (" + host.error() + "); this page is shown the normal way.");
        }
    }

    /** The next tap on the page does not click: it copies a css selector for that element (paste it into a workflow step). */
    void startPick() {
        js("__turbobox.pick(true)");
    }

    private boolean miniHosted;   // the private display was made for the Mini window and goes when it closes

    /**
     * For the Mini window: a page that is shown in the window is moved to a private display of the size it has, so the Mini window
     * only ever shows a picture of it and the page itself is never resized or scaled (which clipped and blurred it).
     */
    void hostForMini(int w, int h) {
        if (pdisplay != null || webView == null || app == null || w < 16 || h < 16) return;
        leaveHost();
        android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
        OffscreenHost host = new OffscreenHost(app, "mini" + slot, webView, w, h, dm.densityDpi);
        if (host.start()) {
            pdisplay = host;
            miniHosted = true;
        }
    }

    void leaveMiniHost() {
        if (!miniHosted) return;
        miniHosted = false;
        leavePrivate();
    }

    /**
     * On a private display the page is laid out the way a phone browser does without a viewport tag: at the display's own width, at
     * scale 1, so it always fills the display and nothing is cut off or left empty. (Wide-viewport fitting is for the normal view.)
     */
    private void fillMode(boolean on) {
        if (webView == null) return;
        WebSettings st = webView.getSettings();
        st.setUseWideViewPort(!on);
        st.setLoadWithOverviewMode(!on);
    }

    void leavePrivate() {
        OffscreenHost h = pdisplay;
        pdisplay = null;
        if (h != null) h.stop();
    }

    /** The text the person typed for the field the page asked about. */
    void setField(String value, boolean submit) {
        js("__turbobox.setField(" + JSONObject.quote(value == null ? "" : value) + "," + submit + ")");
    }

    /** A screen shows the page again (or it closed): take it off the private display. */
    void leaveHost() {
        OffscreenHost h = keepHost;
        keepHost = null;
        if (h != null) h.stop();
    }

    /** Starts the rolling recording of this page: what is on screen, and the sound the page plays. */
    void startRecording() {
        if (!active || isRecording() || app == null) return;
        leaveHost();   // the recorder hosts the page itself when no screen can be copied
        int w = webView == null || webView.getWidth() < 16 ? 720 : webView.getWidth();
        int h = webView == null || webView.getHeight() < 16 ? 1280 : webView.getHeight();
        BufferRecorder r = new BufferRecorder(app, slot, title(), w, h, new BufferRecorder.Listener() {
            @Override
            public void onNotice(String message) {
                main.post(() -> notice(message));
            }

            @Override
            public void onError(String message) {
                main.post(() -> {
                    js("__turbobox.setTap(false)");
                    for (Listener l : listeners) l.onRecording(Session.this, false, message);
                    SessionService.refresh();
                });
            }
        });
        if (!r.start()) {
            notice("Could not start the recording: " + r.lastError());
            return;
        }
        recorder = r;
        recorder.setSource(frameWindow, webView);
        recorder.setPrivate(pdisplay);
        js("__turbobox.setTap(true)");
        if (!Prefs.captionsOff(app) && Transcriber.unavailableReason(app) == null) startTranscription();   // captions come with every recording
        for (Listener l : listeners) l.onRecording(this, true, "");
        SessionService.refresh();
    }

    boolean isTranscribing() {
        return recorder != null && recorder.isTranscribing();
    }

    private void startTranscription() {
        if (recorder == null) return;
        recorder.startTranscribing(Prefs.transcribeLang(app), text -> notice(text));
        for (Listener l : listeners) l.onRecording(this, isRecording(), "");
    }

    void stopRecording() {
        if (recorder == null) return;
        BufferRecorder r = recorder;
        recorder = null;
        js("__turbobox.setTap(false)");
        r.stop();
        for (Listener l : listeners) l.onRecording(this, false, "");
        SessionService.refresh();
        if (wfRunnerDone && wfLock && getRemainingMs() < 0) {
            wfLock = false;   // the workflow is over and so is its recording: the page goes back to its own size
            applyLock();
        }
        // The recorder was hosting the page with no screen; its own clean-up is already queued, so host it after that.
        if (frameWindow == null) main.post(this::hostWithoutScreen);
    }

    // ---- stepping away -----------------------------------------------------------------------------

    /**
     * Pause and record: freeze and silence the live page on this phone, then make sure the page is recording and mark the
     * moment. The two are independent afterwards. False when it could not start recording.
     */
    boolean stepAway() {
        if (!active) return false;
        if (awayAtWall != 0 && frozen && isRecording()) return true;
        // Exactly "pause, then record": the pause is its own state (the Pause button shows it, and letting it go does not touch the
        // recording); the moment is only remembered so the replay of what was missed can start there.
        if (awayAtWall == 0) awayAtWall = System.currentTimeMillis();
        setFrozen(true);
        if (!isRecording()) startRecording();
        if (!isRecording()) return false;
        mark("Paused");
        return true;
    }

    /** Back without a replay (a workflow's "step back"): the live page is shown and heard again. */
    void stepBack() {
        awayAtWall = 0;
        catchingUp = false;
        setFrozen(false);
    }

    /** A bookmark in the buffer (the moment you stepped away, a topic starting). */
    void mark(String label) {
        if (recorder != null) recorder.mark(label);
    }

    // ---- WebView -------------------------------------------------------------------------------

    private WebView createWebView() {
        WebView wv = new WebView(new MutableContextWrapper(app));
        // The profile first: it has to be chosen before the WebView is used for anything else.
        String wantedProfile = pin == null ? null : profileFor(pin);
        if (wantedProfile != null) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(wantedProfile);
                WebViewCompat.setProfile(wv, wantedProfile);
                profileName = wantedProfile;
                wipeProfile = pin.incognito && pin.wipeOnClose;
            } else {
                pin.incognito = false;
                main.post(() -> notice("This phone's WebView is too old for separate profiles or incognito: this page shares sign-ins with the others."));
            }
        }
        WebSettings st = wv.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        // Ask for the desktop layout of the site, and let it be pinch-zoomed on a phone.
        AdBlock.ensure(app);
        mobileUa = st.getUserAgentString();
        mobile = pin != null && pin.mobile;
        applyMode(st);
        // WebView adds "X-Requested-With: <this app's package>" to every request. Google's sign-in (YouTube) and others read
        // it to refuse "embedded browsers", so send it to no site at all.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(st, Collections.<String>emptySet());
        }
        st.setUseWideViewPort(true);
        st.setLoadWithOverviewMode(true);
        st.setSupportZoom(true);
        st.setSupportMultipleWindows(Prefs.newWindows(app));   // a page's new-window requests reach onCreateWindow below
        wv.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);   // no stretch or pull past the end of the page
        st.setBuiltInZoomControls(true);
        st.setDisplayZoomControls(false);
        CookieManager cookies = CookieManager.getInstance();
        if (profileName != null) cookies = ProfileStore.getInstance().getProfile(profileName).getCookieManager();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(wv, true);

        // Tell the page how wide its area really is (a floating window or half of a split screen is narrower than the
        // screen), so it lays out to fit instead of showing one corner.
        wv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l;
            if ((or - ol) > 0 && (ob - ot) > 0 && (w != or - ol || (b - t) != ob - ot)) {
                js("__turbobox.resized()");   // keeps the scroll position
                js("__turbobox.refit()");     // and the scale fits the new size from scratch
            }
            if (w > 0 && w != or - ol) {
                viewCssWidth = Math.round(w / v.getResources().getDisplayMetrics().density);
                js("__turbobox.setViewWidth(" + viewCssWidth + ")");
                js("__turbobox.setViewPx(" + w + ")");
            }
        });
        wv.addJavascriptInterface(new Bridge(), "TurboBoxBridge");
        // Before any page script runs, where the browser supports it; the callbacks below cover the rest
        // (the script is idempotent).
        registerStartScript(wv);
        wv.setWebViewClient(new WebViewClient() {
            // Android took the browser's rendering process (low memory, usually, with several pages open): without this the whole app
            // would be taken down with it. The page gets a new view and loads the address it was on.
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                final boolean crashed = detail != null && detail.didCrash();
                main.post(() -> recoverFromRendererLoss(view, crashed));
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                currentUrl = url == null ? "" : url;
                allowSite(url);
                if (mediaPlaying) {
                    mediaPlaying = false;
                    for (Listener l : listeners) l.onMedia(Session.this);
                }
                if (!wipeProfile) SiteData.seen(app, profileName == null ? "" : profileName, url);
                pageLoaded = false;
                blockedCount = 0;
                muteMisses = 0;
                muteWarned = false;
                pageWantsMic = false; // a new document starts without the virtual mic; it will ask again
                stopCapture();
                view.evaluateJavascript(pageScript(), null);
                hideAds(view, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageLoaded = !"about:blank".equals(url);
                view.evaluateJavascript(pageScript(), null);
                hideAds(view, url);
                // A page opened with no screen (a workflow) may have measured itself before it had a size: tell it the size it has now.
                main.postDelayed(() -> {
                    if (webView != null && active && webView.getWidth() > 0) {
                        js("__turbobox.setViewPx(" + webView.getWidth() + ")");
                        js("__turbobox.refit()");
                    }
                }, 600);
            }

            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                try {
                if (adsBlocked() && AdBlock.shouldBlock(request.getUrl().toString(), currentUrl, request.isForMainFrame(),
                        request.getRequestHeaders().get("Accept"))) {
                    blockedCount++;
                    noteBlocked(request.getUrl().toString());
                    return new android.webkit.WebResourceResponse("text/plain", "utf-8", 200, "Blocked", Collections.<String, String>emptyMap(),
                            new java.io.ByteArrayInputStream(new byte[0]));
                }
                } catch (RuntimeException e) {
                    // A blocker problem must never break the page: let the request through.
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                if (request != null && request.isForMainFrame()) {
                    noteNav("go " + request.getUrl() + (request.isRedirect() ? " (redirect)" : "") + (request.hasGesture() ? " (tap)" : "")
                            + " " + request.getMethod());
                }
                // A page that tries to open another app (a launcher page trying a custom scheme such as appname://, others intent: or market:) must
                // not be replaced by WebView's "unknown scheme" error page: the attempt is dropped and the page stays, so its own
                // "continue on this browser" choice is still there.
                Uri u = request == null ? null : request.getUrl();
                String sc = u == null || u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                if (sc.isEmpty() || sc.equals("http") || sc.equals("https") || sc.equals("about") || sc.equals("data")
                        || sc.equals("blob") || sc.equals("file") || sc.equals("javascript")) return false;
                noteNav("refused to open another app: " + u);
                main.post(() -> notice("Not opening another app (" + sc + ":); the page stays here."));
                return true;
            }

            @Override
            public void onReceivedError(WebView view, android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame() && error != null) {
                    lastError = error.getErrorCode() + " " + error.getDescription() + " at " + request.getUrl();
                    noteNav("FAILED " + error.getDescription() + " " + request.getUrl());
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                currentUrl = url == null ? "" : url;
                for (Listener l : listeners) l.onNavigation(Session.this);
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            /**
             * A link that opens in a new tab or a script's window.open. Only after a tap (a page that opens windows by itself is
             * an ad). The new window is a throwaway view whose first address is loaded in this page instead, in the same profile,
             * so a launcher page's "continue in the browser" lands here.
             */
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                noteNav("new window requested" + (isUserGesture ? " (tap)" : " (no tap: refused)"));
                if (!isUserGesture || resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) return false;
                final WebView temp = new WebView(view.getContext());
                try {
                    if (profileName != null && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        WebViewCompat.setProfile(temp, profileName);
                    }
                } catch (RuntimeException ignored) {
                    // Falls back to the shared store; the address is loaded in this page anyway.
                }
                final boolean[] taken = {false};
                temp.setWebViewClient(new WebViewClient() {
                    private void take(String url) {
                        if (taken[0] || url == null || url.isEmpty() || url.startsWith("about:")) return;
                        taken[0] = true;
                        noteNav("new window -> this page: " + url);
                        main.post(() -> {
                            if (webView == view) view.loadUrl(url);
                            temp.destroy();
                        });
                    }

                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) {
                        take(r.getUrl().toString());
                        return true;
                    }

                    @Override
                    public void onPageStarted(WebView v, String url, android.graphics.Bitmap favicon) {
                        take(url);
                    }
                });
                main.postDelayed(() -> {
                    if (!taken[0]) {
                        taken[0] = true;
                        temp.destroy();   // it never went anywhere
                    }
                }, 15000);
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(temp);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public boolean onJsBeforeUnload(WebView view, String url, String message, android.webkit.JsResult result) {
                result.confirm();   // "Leave this page?" is always answered yes: closing a page must work
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // Only for the page that was opened (and its own subdomains), only what its privacy switches allow.
                List<String> allowed = new ArrayList<>();
                if (hostAllowed(request.getOrigin())) {
                    for (String r : request.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && micAllowed) allowed.add(r);
                        // Widevine (Netflix-style protected video): the page asks for the DRM key system through this resource.
                        if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r) && pin != null && pin.allowDrm) allowed.add(r);
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && cameraAllowed
                                && app.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            allowed.add(r);
                        }
                    }
                }
                if (allowed.isEmpty()) {
                    request.deny();
                } else {
                    request.grant(allowed.toArray(new String[0]));
                }
            }

            // The page's own full-screen button (a video's, YouTube's): the screen shows the view the page hands over.
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null || listeners.isEmpty()) {
                    callback.onCustomViewHidden();   // nothing to show it on (no screen is open) or already full screen
                    return;
                }
                customView = view;
                customCallback = callback;
                for (Listener l : listeners) l.onFullscreen(Session.this, view);
            }

            @Override
            public void onHideCustomView() {
                exitFullscreen();
            }

            @Override
            public void onReceivedIcon(WebView view, android.graphics.Bitmap icon) {
                if (pin != null && !pin.temporary && icon != null) Favicons.saveIfBetter(app, pin.id, icon);
            }
        });
        return wv;
    }

    /** assets/session.js: desktop emulation, mic selection, mute, volume, level meters, audio tap, workflow steps. */
    private String sessionScript() {
        if (script == null) {
            try (InputStream in = app.getAssets().open("session.js")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                script = out.toString("UTF-8");
            } catch (IOException e) {
                script = "";
            }
        }
        return script;
    }

    /** The script plus the current settings, so a freshly loaded page starts in the right state. */
    private String pageScript() {
        try {
            JSONObject settings = new JSONObject()
                    .put("muted", silenced()).put("volume", effectiveVolume()).put("aec", aec).put("virtualDevices", Prefs.virtualDevices(app)).put("privateDisplay", pdisplay != null).put("shape", Pin.ASPECTS[effectiveAspect()]).put("pageWidth", effectivePageWidth()).put("cursorMode", cursorMode).put("zoom", effectiveZoom())
                    .put("micGain", micGain).put("micLabel", micLabel())
                    .put("tap", isRecording()).put("micAllowed", micAllowed).put("cameraAllowed", cameraAllowed).put("localMute", frozen)
                    .put("keepVisible", Prefs.keepPlaying(app)).put("desktop", !mobile);
            if (adsBlocked()) {
                // The same answer as the bridge gives at document start, for a page whose script ran before the bridge was there.
                settings.put("scriptlets", new org.json.JSONArray(AdBlock.scriptletsJson(FilterEngine.hostOf(currentUrl.toLowerCase(java.util.Locale.ROOT)))));
            }
            if (viewCssWidth > 0) settings.put("viewWidth", viewCssWidth);
            settings.put("dsf", app.getResources().getDisplayMetrics().density);   // the density the WebView was created with: what its CSS pixels are
            if (webView != null && webView.getWidth() > 0) settings.put("viewPx", webView.getWidth());
            return sessionScript() + "\nwindow.__turbobox.configure(" + settings + ");"
                    + (callMeter ? "\nwindow.__turbobox.setMeter(true);" : "");
        } catch (JSONException e) {
            return sessionScript();
        }
    }

    /** Messages from the page's script (levels, the mic list, page info, audio); they arrive off the main thread. */
    private final class Bridge {
        @JavascriptInterface
        public void post(final String type, final String data) {
            main.post(() -> dispatch(type, data));
        }

        /** Which page scriptlets (see assets/adblock_builtin.txt) the page script should run on this host, as a JSON array. */
        @JavascriptInterface
        public String adScriptlets(String host) {
            try {
                return adsBlocked() ? AdBlock.scriptletsJson(host) : "[]";
            } catch (RuntimeException e) {
                return "[]";
            }
        }
    }

    private void dispatch(String type, String data) {
        if (type == null || data == null) return;
        try {
            switch (type) {
                case "level":
                    for (Listener l : listeners) l.onLevel(this, Float.parseFloat(data));
                    break;
                case "audio":
                    if (recorder != null) recorder.feedAudio(Base64.decode(data, Base64.DEFAULT));
                    break;
                case "loopback": {
                    JSONObject o = new JSONObject(data);
                    for (Listener l : listeners) {
                        l.onLoopback(this, o.optString("state"), (float) o.optDouble("peak", 0),
                                o.optString("verdict"), o.optString("message"));
                    }
                    break;
                }
                case "fsrestore":
                    break;   // asked again for full screen; a refusal is silent (the video simply keeps playing in the page)
                case "media":
                    mediaPlaying = "1".equals(data);
                    main.post(SessionService::refresh);
                    for (Listener l : listeners) l.onMedia(this);
                    break;
                case "field": {
                    JSONObject o = new JSONObject(data);
                    main.post(() -> {
                        for (Listener l : listeners) l.onField(this, o.optString("value"), o.optBoolean("multi"));
                    });
                    break;
                }
                case "picked": {
                    JSONObject o = new JSONObject(data);
                    final String sel = "css:" + o.optString("selector");
                    main.post(() -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("selector", sel));
                        notice("Copied to the clipboard: " + sel);
                    });
                    break;
                }
                case "fieldend":
                    main.post(() -> {
                        for (Listener l : listeners) l.onFieldEnd(this);
                    });
                    break;
                case "fsratio": {
                    float r = Float.parseFloat(data);
                    fullscreenRatio = customView != null && r > 0.2f && r < 6f ? r : 0f;
                    for (Listener l : listeners) l.onAspect(this);
                    break;
                }
                case "vmic":
                    pageWantsMic = "on".equals(data);
                    if (pageWantsMic) startCapture(); else stopCapture();
                    break;
                case "info": {
                    JSONObject o = new JSONObject(data);
                    String text = "user agent: " + o.optString("ua")
                            + "\nplatform: " + o.optString("platform")
                            + "\nlayout width: " + o.optInt("width") + " px (pixel ratio " + o.optString("dpr") + ")"
                            + "\nviewport: " + o.optString("viewport")
                            + "\nlayout repairs so far: " + layoutRepairs + ", view " + (webView == null ? 0 : webView.getWidth()) + "x" + (webView == null ? 0 : webView.getHeight())
                            + "\nzoom " + o.optString("zoom") + ", asked layout area " + o.optInt("viewW") + " px wide, page height " + o.optInt("innerH")
                            + " px, page scale " + o.optString("vvScale")
                            + "\nmicrophone: virtual, fed from " + (micKey.isEmpty() ? "the system default input" : micKey)
                            + "\nclient hint mobile: " + o.optString("uaMobile")
                            + "\npage: " + o.optString("host")
                            + "\nmic API: " + o.optString("mediaDevices")
                            + "\ncalls open: " + o.optInt("calls")
                            + "\naudio: " + o.optString("audio")
                            + "\nads: " + (adsBlocked() ? blockedCount + " requests blocked on this page" + lastBlocked() : "blocking is off")
                            + (lastError.isEmpty() ? "" : "\nlast page error: " + lastError)
                            + navTrail();
                    for (Listener l : listeners) l.onInfo(this, text);
                    break;
                }
                default:
                    break;
            }
        } catch (JSONException | IllegalArgumentException ignored) {
            // Malformed message from the page: ignore.
        }
    }

    /**
     * May this origin have the microphone or camera? The pinned page's own site and its subdomains, and any site the page
     * itself has navigated to (call apps redirect, e.g. to another domain of the same company, and then ask from there).
     */
    private boolean hostAllowed(Uri origin) {
        String host = origin == null ? null : origin.getHost();
        if (host == null || allowedRoots.isEmpty()) return false;
        String root = rootDomain(host);
        return allowedRoots.contains(root);
    }

    private void allowSite(String url) {
        String host = url == null ? null : Uri.parse(url).getHost();
        if (host != null && !host.isEmpty()) allowedRoots.add(rootDomain(host));
    }

    /** "a.b.example.com" -> "example.com"; "a.example.co.nz" -> "example.co.nz". */
    static String rootDomain(String host) {
        return Hosts.rootDomain(host);
    }

    static String desktopUserAgent(String mobile) {
        Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(mobile == null ? "" : mobile);
        String major = m.find() ? m.group(1) : "120";
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                + major + ".0.0.0 Safari/537.36";
    }

    private volatile String currentUrl = "";   // the page's address, kept here because WebView.getUrl() may only be called on the main thread
    private int blockedCount;     // requests answered with nothing on this page load, for Page info
    private final java.util.ArrayDeque<String> blockedLog = new java.util.ArrayDeque<>();   // the newest few blocked addresses, for Page info
    private volatile String lastError = "";   // the last main-page load failure, for Page info
    private final java.util.ArrayDeque<String> navLog = new java.util.ArrayDeque<>();   // the newest main-frame navigations, for Page info

    private void noteNav(String line) {
        synchronized (navLog) {
            navLog.addLast(line.length() > 200 ? line.substring(0, 200) + "..." : line);
            while (navLog.size() > 20) navLog.removeFirst();
        }
    }

    private String navTrail() {
        synchronized (navLog) {
            StringBuilder sb = new StringBuilder();
            for (String l : navLog) sb.append("\n  ").append(l);
            return sb.length() == 0 ? "" : "\nnavigation trail:" + sb;
        }
    }

    private void noteBlocked(String url) {
        String shown = url.length() > 110 ? url.substring(0, 110) + "..." : url;
        synchronized (blockedLog) {
            blockedLog.addLast(shown);
            while (blockedLog.size() > 25) blockedLog.removeFirst();
        }
    }

    private String lastBlocked() {
        synchronized (blockedLog) {
            StringBuilder sb = new StringBuilder();
            for (String u : blockedLog) sb.append("\n  blocked: ").append(u);
            return sb.toString();
        }
    }

    /** Ad blocking applies to this page: the app switch is on and this page has not been exempted. */
    private boolean adsBlocked() {
        return app != null && AdBlock.enabled(app) && (pin == null || !pin.noAdblock);
    }

    private void hideAds(WebView view, String url) {
        if (!adsBlocked()) return;
        String script = AdBlock.hidingScript(url);
        if (script != null) view.evaluateJavascript(script, null);
    }

    /** Client hints say "desktop Linux Chrome" too, since some sites read them instead of the UA string. */
    static String mobileUserAgent(String mobile) {
        // WebView's own string carries "; wv" and "Version/4.0", which sign-in pages read as "embedded browser".
        return (mobile == null ? "" : mobile).replace("; wv)", ")").replace("Version/4.0 ", "");
    }

    static void applyClientHints(WebSettings st, String mobileUa, boolean desktop) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return;
        Matcher m = Pattern.compile("Chrome/(\\d+)").matcher(mobileUa == null ? "" : mobileUa);
        String major = m.find() ? m.group(1) : "120";
        String full = major + ".0.0.0";
        List<UserAgentMetadata.BrandVersion> brands = new ArrayList<>();
        brands.add(new UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Chromium").setMajorVersion(major).setFullVersion(full).build());
        brands.add(new UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Google Chrome").setMajorVersion(major).setFullVersion(full).build());
        brands.add(new UserAgentMetadata.BrandVersion.Builder()
                .setBrand("Not_A Brand").setMajorVersion("24").setFullVersion("24.0.0.0").build());
        UserAgentMetadata.Builder mdb = new UserAgentMetadata.Builder()
                .setBrandVersionList(brands)
                .setFullVersion(full)
                .setPlatform(desktop ? "Linux" : "Android")
                .setPlatformVersion(desktop ? "6.5.0" : "14.0.0")
                .setArchitecture(desktop ? "x86" : "")
                .setBitness(desktop ? 64 : 0)
                .setModel("")
                .setMobile(!desktop);
        // Without this the form-factor hint still says "Mobile" next to a desktop platform, which no real desktop browser sends.
        if (desktop && WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)) {
            mdb.setFormFactors(Collections.singletonList(UserAgentMetadata.FORM_FACTOR_DESKTOP));
        }
        WebSettingsCompat.setUserAgentMetadata(st, mdb.build());
    }
}
