package app.turbobox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs workflows: opens each of the workflow's pinned pages in a free slot (or uses the slot it is already open in; when
 * A and B are busy it borrows a temporary extra slot), then does the steps one after another on each page, the pages
 * side by side. Click, type and wait steps are tried again every half second until they work or run
 * out of time. The page, the steps and the waiting all go on with the screen off: the foreground service and a
 * wake lock keep the process running, and every step is driven from here, not from page timers (which Android
 * slows down for a page nobody is looking at). Main thread only.
 */
final class WorkflowRunner {
    private static final String CHANNEL_ID = "workflows";
    private static final long OPEN_TIMEOUT_MS = 90_000;
    private static final long RETRY_MS = 500;
    private static final long ANSWER_MS = 4_000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Run> RUNS = new java.util.LinkedHashMap<>();   // one per workflow and page: "workflowId:pinId"
    private static final Map<String, List<String>> LOGS = new HashMap<>();
    private static PowerManager.WakeLock wakeLock;
    private static Run focusHolder;   // the run whose "focus" step is in force; others wait until it finishes

    private WorkflowRunner() {
    }

    static boolean anyRunning() {
        return !RUNS.isEmpty();
    }

    static boolean isRunning(String workflowId) {
        for (Run r : RUNS.values()) if (r.wf.id.equals(workflowId)) return true;
        return false;
    }

    /** One line per running workflow (and page, when it runs on several) for the notification. */
    static List<String> statusLines() {
        List<String> out = new ArrayList<>();
        for (Run r : RUNS.values()) {
            out.add("Workflow " + r.wf.name + (r.group.runs > 1 ? " on " + r.pinName() : "")
                    + ": step " + Math.max(1, r.index + 1) + " of " + r.steps.size());
        }
        return out;
    }

    /** The log of the latest run of this workflow (kept in memory until the app is closed). */
    static List<String> log(String workflowId) {
        List<String> l = LOGS.get(workflowId);
        return l == null ? new ArrayList<String>() : new ArrayList<>(l);
    }

    static void stop(String workflowId) {
        for (Run r : new ArrayList<>(RUNS.values())) if (r.wf.id.equals(workflowId)) r.finish(false, "stopped");
    }

    /** The runs of one start of a workflow (one per page): the result is reported once, when the last one ends. */
    private static final class Group {
        final Workflow wf;
        int runs;
        int open;
        final List<String> failures = new ArrayList<>();

        Group(Workflow wf) {
            this.wf = wf;
        }
    }

    /** Starts a workflow on each of its pages; false (with the reason logged) when it cannot start. */
    static boolean start(Context context, String workflowId, boolean manual) {
        return startInternal(context, workflowId, manual, null, false);
    }

    /**
     * A scheduled start: only the given pages ({@code only}, or all when null), leaving out the pages that have a schedule of their own
     * when {@code skipOwnSchedule} is set (they run at their own time with the same steps).
     */
    static boolean startPages(Context context, String workflowId, java.util.Collection<String> only, boolean skipOwnSchedule) {
        return startInternal(context, workflowId, false, only, skipOwnSchedule);
    }

    private static boolean pageBusy(String workflowId, String pinId) {
        return RUNS.containsKey(workflowId + ":" + pinId);
    }

    private static final Map<String, Runnable> WHEN_DONE = new HashMap<>();

    /** Runs a workflow on one page (whatever pages it lists) and calls {@code done} when that run ends, successful or not. False: not started. */
    static boolean startForPage(Context context, String workflowId, String pinId, Runnable done) {
        String key = workflowId + ":" + pinId;
        if (pageBusy(workflowId, pinId)) return false;
        WHEN_DONE.put(key, done);
        boolean ok = startInternal(context, workflowId, false, java.util.Collections.singleton(pinId), false, true);
        if (!ok) WHEN_DONE.remove(key);
        return ok;
    }

    private static boolean startInternal(Context context, String workflowId, boolean manual, java.util.Collection<String> only, boolean skipOwnSchedule) {
        return startInternal(context, workflowId, manual, only, skipOwnSchedule, false);
    }

    private static boolean startInternal(Context context, String workflowId, boolean manual, java.util.Collection<String> only, boolean skipOwnSchedule, boolean anyPage) {
        Context app = context.getApplicationContext();
        Workflow wf = WorkflowStore.find(app, workflowId);
        if (wf == null) return false;
        if (!manual && !Prefs.workflowsOn(app)) return false;   // workflows are switched off: only "Run now" starts one
        if (manual && isRunning(workflowId)) return false;
        if (!isRunning(workflowId)) LOGS.put(workflowId, new ArrayList<String>());
        List<WorkflowParser.Step> steps;
        Group group = new Group(wf);
        try {
            steps = WorkflowParser.parse(wf.steps);
        } catch (WorkflowParser.ParseError e) {
            Run dead = new Run(app, wf, new ArrayList<WorkflowParser.Step>(), "", group);
            group.runs = group.open = 1;
            dead.log(e.getMessage());
            dead.finish(false, e.getMessage());
            return false;
        }
        List<String> ids = new ArrayList<>();
        for (String id : anyPage && only != null ? new ArrayList<>(only) : wf.pinIds) {
            if (PinStore.find(app, id) == null) continue;
            if (only != null && !only.contains(id)) continue;
            if (skipOwnSchedule && wf.hasOwnSchedule(id)) continue;
            if (pageBusy(workflowId, id)) continue;   // that page is still running an earlier start
            ids.add(id);
        }
        if (ids.isEmpty()) {
            if (only != null || skipOwnSchedule || !wf.pinIds.isEmpty()) return false;   // every page is busy, or all of them have their own times
            boolean needs = false;
            for (WorkflowParser.Step st : steps) needs |= WorkflowParser.needsPage(st.kind);
            if (needs) {
                Run dead = new Run(app, wf, steps, "", group);
                group.runs = group.open = 1;
                dead.log("No pinned page is chosen for this workflow");
                dead.finish(false, "no pinned page is chosen for this workflow");
                return false;
            }
            ids.add("");   // a workflow with no page: one run that only does what needs none
        }
        group.runs = group.open = ids.size();
        List<Run> mine = new ArrayList<>();
        for (String id : ids) {
            Run run = new Run(app, wf, steps, id, group);
            RUNS.put(workflowId + ":" + id, run);
            mine.add(run);
        }
        acquire(app);
        SessionService.ensure(app);
        for (Run run : mine) {
            run.log((manual ? "Started by hand" : "Started by its schedule") + ", " + steps.size() + " steps");
            MAIN.post(run::begin);
        }
        if (manual && !ids.get(0).isEmpty()) {
            // Started by hand: show the first page, so it has a window to be recorded from (a timed run with the screen off has none).
            app.startActivity(new Intent(app, SessionActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .setAction(SessionActivity.ACTION_OPEN_PIN).putExtra(SessionActivity.EXTRA_PIN, ids.get(0)));
        }
        return true;
    }

    private static void acquire(Context app) {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "turbobox:workflow");
            wakeLock.setReferenceCounted(false);
        }
        if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L); // a stuck run cannot hold the phone awake forever
    }

    private static void releaseIfIdle() {
        if (RUNS.isEmpty() && wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    private static final class Run {
        final Context app;
        final Workflow wf;
        final List<WorkflowParser.Step> steps;
        final String pinId;
        final Group group;
        int index = -1;
        Session session;
        boolean ownsTemporary;   // this run borrowed an extra slot for its page
        boolean finished;
        long waitUntil;
        int attemptToken;

        Run(Context app, Workflow wf, List<WorkflowParser.Step> steps, String pinId, Group group) {
            this.app = app;
            this.wf = wf;
            this.steps = steps;
            this.pinId = pinId;
            this.group = group;
        }

        String pinName() {
            Pin p = PinStore.find(app, pinId);
            return p == null ? "a page" : p.name;
        }

        void log(String line) {
            List<String> l = LOGS.get(wf.id);
            if (l == null) {
                l = new ArrayList<>();
                LOGS.put(wf.id, l);
            }
            l.add(String.format(Locale.US, "%tT  %s%s", System.currentTimeMillis(), group.runs > 1 ? "[" + pinName() + "] " : "", line));
            if (l.size() > 200) l.remove(0);
        }

        void begin() {
            if (finished) return;
            if (pinId.isEmpty()) {
                next();   // no page: the steps that need none
                return;
            }
            Pin pin = PinStore.find(app, pinId);
            if (pin == null) {
                finish(false, "the pinned page for this workflow no longer exists");
                return;
            }
            session = Sessions.forPin(pin.id);
            if (session == null) {
                int slot = Sessions.firstFreeSlot();
                if (slot < 0) slot = Sessions.firstFreeAnySlot();   // A and B are busy: borrow a temporary extra page
                if (slot < 0) {
                    finish(false, "every page slot is busy; close a page first");
                    return;
                }
                session = Sessions.get(slot);
                ownsTemporary = session.isTemporary();
                log("Opening " + pin.name + " in a slot"
                        + (ownsTemporary ? ", a temporary extra page (all four page slots are busy). Open it from the tabs." : ""));
                session.open(app, pin);
                session.setWorkflowLock(true);   // the page's workflow recording size (if it has one) from the first moment
                waitUntil = System.currentTimeMillis() + OPEN_TIMEOUT_MS;
                awaitLoad(this::next);
            } else {
                log("Using " + pin.name + ", already open (slot " + (session.slot + 1) + ")");
                session.setWorkflowLock(true);
                next();
            }
        }

        /** Calls {@code then} once the page has loaded, or after a long wait if it never reports that. */
        void awaitLoad(Runnable then) {
            if (finished) return;
            if (!session.isActive()) {
                finish(false, "the page was closed");
            } else if (session.isPageLoaded()) {
                then.run();
            } else if (System.currentTimeMillis() > waitUntil) {
                // Some pages never report "finished" (a stream, a long poll). The steps retry anyway, so go on.
                log("The page is still loading after " + OPEN_TIMEOUT_MS / 1000 + " s; carrying on");
                then.run();
            } else {
                MAIN.postDelayed(() -> awaitLoad(then), RETRY_MS);
            }
        }

        void next() {
            if (finished) return;
            index++;
            SessionService.refresh();
            if (index >= steps.size()) {
                finish(true, "done");
                return;
            }
            MAIN.postDelayed(this::runStep, 300);
        }

        void runStep() {
            if (finished) return;
            WorkflowParser.Step s = steps.get(index);
            if (session == null && WorkflowParser.needsPage(s.kind)) {
                finish(false, "step " + (index + 1) + " (" + s.raw + ") needs a page");
                return;
            }
            if (session != null && !session.isActive() && s.kind != WorkflowParser.Kind.OPEN) {
                finish(false, "the page was closed before step " + (index + 1));
                return;
            }
            // Every step acts on the page this run was started for: if the session it holds is not showing that page any more, look it
            // up again, and stop rather than click on another page.
            if (session != null && !pinId.isEmpty() && (session.pin() == null || !session.pin().id.equals(pinId))) {
                Session again = Sessions.forPin(pinId);
                if (again == null) {
                    finish(false, "the page for this run (" + pinName() + ") is not open any more");
                    return;
                }
                log("  the page is now in another slot; following it");
                session = again;
            }
            log("Step " + (index + 1) + ": " + s.raw + (session != null && session.privateDisplay() != null ? "   [page on a private display]" : ""));
            if (s.condition != 0 && session != null) {
                boolean onMobile = session.isMobile();
                if ((s.condition == 1) != onMobile) {
                    log("  skipped: the page is on the " + (onMobile ? "mobile" : "desktop") + " site");
                    next();
                    return;
                }
            }
            switch (s.kind) {
                case OPEN:
                    if (!session.isActive()) {
                        Pin pin = PinStore.find(app, pinId);
                        if (pin == null) {
                            finish(false, "the pinned page no longer exists");
                            return;
                        }
                        session.open(app, pin);
                        session.setWorkflowLock(true);
                    } else {
                        session.reload();
                    }
                    waitUntil = System.currentTimeMillis() + OPEN_TIMEOUT_MS;
                    awaitLoad(this::next);
                    break;
                case WAIT:
                    MAIN.postDelayed(this::next, s.seconds * 1000);
                    break;
                case MUTE:
                    session.setMuted(true);
                    next();
                    break;
                case UNMUTE:
                    session.setMuted(false);
                    next();
                    break;
                case VOLUME:
                    session.setVolume(s.number / 100f);
                    next();
                    break;
                case HANGUP: {
                    final String after = StepTemplates.duration(s.seconds);
                    session.arm(s.seconds * 1000, () -> log("Final action finished: the " + after + " timer ran out and the page was closed"));
                    log("  the page closes in " + after + " (the hang-up timer); the workflow's last action is logged then");
                    next();
                    break;
                }
                case RECORD_START:
                    session.startRecording();
                    next();
                    break;
                case RECORD_STOP:
                    session.stopRecording();
                    next();
                    break;
                case STEP_AWAY:
                    if (!session.stepAway()) {
                        finish(false, "step " + (index + 1) + " (" + s.raw + "): the recording could not start");
                        return;
                    }
                    next();
                    break;
                case STEP_BACK:
                    session.stepBack();
                    next();
                    break;
                case TRANSCRIBE_ON:
                case TRANSCRIBE_OFF:
                    log("Live captions are automatic with every recording now (Settings turns them off); this step does nothing.");
                    next();
                    break;
                case MARK:
                    session.mark(s.text.isEmpty() ? "Workflow " + wf.name : s.text);
                    next();
                    break;
                case CLOSE:
                    session.close("closed by workflow " + wf.name);
                    next();
                    break;
                case PAUSE:
                    session.setFrozen(true);
                    next();
                    break;
                case RESUME:
                    session.stepBack();
                    next();
                    break;
                case CLOSE_OTHERS:
                case CLOSE_ALL:
                    for (Session other : Sessions.active()) {
                        boolean mine = s.kind == WorkflowParser.Kind.CLOSE_OTHERS && wf.pinIds.contains(other.pin() == null ? "" : other.pin().id);
                        if (!mine) other.close("closed by workflow " + wf.name);
                    }
                    next();
                    break;
                case WAIT_UNTIL: {
                    java.util.Calendar t = java.util.Calendar.getInstance();
                    t.set(java.util.Calendar.HOUR_OF_DAY, s.number / 60);
                    t.set(java.util.Calendar.MINUTE, s.number % 60);
                    t.set(java.util.Calendar.SECOND, 0);
                    t.set(java.util.Calendar.MILLISECOND, 0);
                    if (t.getTimeInMillis() <= System.currentTimeMillis()) t.add(java.util.Calendar.DAY_OF_YEAR, 1);
                    long ms = t.getTimeInMillis() - System.currentTimeMillis();
                    log("  waiting " + StepTemplates.duration(ms / 1000) + " until " + String.format(Locale.US, "%02d:%02d", s.number / 60, s.number % 60));
                    MAIN.postDelayed(this::next, ms);
                    break;
                }
                case RUN: {
                    Workflow other = null;
                    for (Workflow w : WorkflowStore.load(app)) if (w.name.equalsIgnoreCase(s.text)) other = w;
                    if (other == null) {
                        finish(false, "step " + (index + 1) + ": there is no workflow named \"" + s.text + "\"");
                        return;
                    }
                    if (other.id.equals(wf.id) || isRunning(other.id)) {
                        log("  " + other.name + " is already running; not started again");
                    } else {
                        start(app, other.id, false);
                        log("  started " + other.name);
                    }
                    next();
                    break;
                }
                case CLOSE_KEEP: {
                    java.util.Set<String> keep = new java.util.HashSet<>(java.util.Arrays.asList(s.text.split(",")));
                    if (s.number == 1) keep.addAll(wf.pinIds);
                    for (Session other : Sessions.active()) {
                        String id = other.pin() == null ? "" : other.pin().id;
                        if (!keep.contains(id)) other.close("closed by workflow " + wf.name);
                    }
                    next();
                    break;
                }
                case FOCUS: {
                    // "this" = the page this run works on; with several pages or workflows running, the first run to focus keeps
                    // the focus until it finishes and later ones are skipped (the tiebreaker).
                    String wantPin = s.text.equals("this") ? pinId : s.text;
                    Session target = wantPin.isEmpty() ? null : Sessions.forPin(wantPin);
                    if (focusHolder != null && focusHolder != this && !focusHolder.finished) {
                        log("  not focused: " + focusHolder.wf.name + (focusHolder.pinId.isEmpty() ? "" : " (" + focusHolder.pinName() + ")") + " already holds the focus");
                    } else if (target == null || !target.isActive()) {
                        log("  not focused: " + (wantPin.isEmpty() ? "this workflow has no page" : "that page is not running"));
                    } else {
                        focusHolder = this;
                        SessionActivity.pendingFocusPin = wantPin;   // taken up when the screen is on and the app is in front
                        try {
                            app.startActivity(new Intent(app, SessionActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    .setAction(SessionActivity.ACTION_OPEN_PIN).putExtra(SessionActivity.EXTRA_PIN, wantPin));
                            log("  focused " + target.title());
                        } catch (RuntimeException e) {
                            log("  could not bring the app up; the page is focused when you open it");
                        }
                    }
                    next();
                    break;
                }
                case MEDIA:
                    MediaKeys.press(app, s.text);
                    next();
                    break;
                case APP:
                    log("  " + MediaKeys.openApp(app, s.text));
                    next();
                    break;
                default:
                    attempt(s, System.currentTimeMillis() + s.withinMs);
                    break;
            }
        }

        /** Tries a page step; on failure tries again until its time is up. */
        void attempt(WorkflowParser.Step s, long deadline) {
            if (finished) return;
            final int token = ++attemptToken;
            final boolean[] answered = {false};
            MAIN.postDelayed(() -> {
                // A click that navigates can take the answer with it; count that as a miss and look again.
                if (!answered[0] && token == attemptToken && !finished) {
                    answered[0] = true;
                    failed(s, deadline, "no answer from the page");
                }
            }, ANSWER_MS);
            session.evalStep(s.toJson(), (ok, message) -> {
                if (answered[0] || finished || token != attemptToken) return;
                answered[0] = true;
                if (ok) {
                    if (!message.isEmpty() && s.kind != WorkflowParser.Kind.WAITFOR) log("  " + message);
                    next();
                } else {
                    failed(s, deadline, message);
                }
            });
        }

        void failed(WorkflowParser.Step s, long deadline, String message) {
            if (System.currentTimeMillis() < deadline) {
                MAIN.postDelayed(() -> attempt(s, deadline), RETRY_MS);
            } else if (s.optional) {
                log("  skipped (optional): " + message);
                next();
            } else {
                finish(false, "step " + (index + 1) + " (" + s.raw + "): " + message);
            }
        }

        void finish(boolean ok, String message) {
            if (finished) return;
            finished = true;
            attemptToken++;
            boolean timerRunning = ok && session != null && session.isActive() && session.getRemainingMs() >= 0;
            log(ok ? (timerRunning ? "Steps finished; the hang-up timer is still counting down" : "Finished") : "Stopped: " + message);
            if (session != null) session.releaseWorkflowLock();
            RUNS.remove(wf.id + ":" + pinId);
            if (focusHolder == this) focusHolder = null;
            // A borrowed page goes when its work is done, unless a hang-up timer is still counting or something went wrong
            // (then it stays open so you can look at it).
            if (ownsTemporary && ok && session != null && session.isActive() && session.getRemainingMs() < 0) {
                session.close("temporary page: workflow " + wf.name + " finished");
            }
            releaseIfIdle();
            if (!ok) group.failures.add(group.runs > 1 ? pinName() + ": " + message : message);
            Runnable then = WHEN_DONE.remove(wf.id + ":" + pinId);
            if (then != null) then.run();
            if (--group.open <= 0) {
                boolean allOk = group.failures.isEmpty();
                report(allOk, allOk ? "done" : String.join("\n", group.failures));
            }
            SessionService.ensure(app);
        }

        void report(boolean ok, String message) {
            WorkflowStore.recordResult(app, wf.id, ok, message);
            if (ok) return;
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Workflow problems", NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(app, wf.id.hashCode(),
                    new Intent(app, WorkflowsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n = new Notification.Builder(app, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_box)
                    .setContentTitle("Workflow \"" + wf.name + "\" did not finish")
                    .setContentText(message)
                    .setStyle(new Notification.BigTextStyle().bigText(message))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build();
            nm.notify(wf.id.hashCode(), n);
        }
    }
}
