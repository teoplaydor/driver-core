package local.secretary;

import static org.junit.Assert.*;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.media.AudioAttributes;
import android.service.notification.NotificationListenerService;
import android.telecom.TelecomManager;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.service.notification.StatusBarNotification;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import com.sun.net.httpserver.HttpServer;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowNotificationManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import io.github.teoplaydor.semsearch.secretary.SecUtil;
import io.github.teoplaydor.semsearch.secretary.Sql.Row;

/**
 * «Секретарь» без сервера на Android 14 (Robolectric), Polza AI — подставной сервер с ответами, как у настоящей (Qwen
 * от Яндекса сначала думает — reasoning, — потом отвечает; цена в рублях): модели Gemini из прошлой версии уступают
 * место Qwen; без ключа — просьба вписать ключ Polza; уведомление — в базу секретаря; в «Тишине» Qwen решает, что
 * важно, и важное показано со звуком; чат: страница из приложения, сообщение — ответ Qwen; голосовое — услышано
 * GigaAM; «Сделал?» при разблокировке; напоминание — точным будильником; «Нейросеть» — в рублях; журнал пишется.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AppTest {
    static final LinkedList<String> answers = new LinkedList<>();
    static final List<String> asked = new ArrayList<>();

    static String polza(String content) {
        return "{\"model\":\"qwen/qwen3.6-35b-a3b\",\"provider\":\"yandex\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
                + io.github.teoplaydor.semsearch.core.MiniJson.write(content) + ",\"reasoning\":\"Thinking process: ...\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":500,\"completion_tokens\":900,\"cost_rub\":0.2088,\"cost\":0.2088}}";
    }

    static void waitFor(String what, Callable<Boolean> c) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            if (c.call()) return;
            Thread.sleep(20);
        }
        fail("timed out: " + what);
    }

    static Notification titled(ShadowNotificationManager snm, String title) {
        for (Notification n : snm.getAllNotifications())
            if (title.equals(String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE)))) return n;
        return null;
    }

    static WebResourceRequest get(String url) {
        return new WebResourceRequest() {
            public Uri getUrl() { return Uri.parse(url); }
            public boolean isForMainFrame() { return false; }
            public boolean isRedirect() { return false; }
            public boolean hasGesture() { return false; }
            public String getMethod() { return "GET"; }
            public Map<String, String> getRequestHeaders() { return new HashMap<>(); }
        };
    }

    static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        return out.toString("UTF-8");
    }

    @Test public void secretaryWithoutServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            InputStream in = ex.getRequestBody();
            String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String r;
            synchronized (asked) {
                asked.add(ex.getRequestURI().getPath() + " " + body);
                r = answers.isEmpty() ? polza("{}") : answers.removeFirst();
            }
            byte[] out = r.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();

        Application app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions("android.permission.POST_NOTIFICATIONS");
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        ShadowNotificationManager snm = Shadows.shadowOf(nm);
        snm.setNotificationPolicyAccessGranted(true);

        // the previous version's Gemini models and key: the models give way to Qwen via Polza, the key stays
        // (2.13's big Qwen saved as the fast model gives way to the 9B; 2.14's — as the smart one — to Gemini via Polza)
        Listener.prefs(app).edit().putString(Core.K_AUDIO, "gemini:gemini-3.1-flash-lite").putString(Core.K_KEY, "AIza-old")
                .putString(Core.K_THINK, "512").putString(Core.K_FAST, "polza:qwen/qwen3.6-35b-a3b@yandex")
                .putString(Core.K_SMART, "polza:qwen/qwen3.6-35b-a3b@yandex").apply();
        // first start: no Polza key — asked for it
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(d);
        assertEquals("Ключ Polza", Shadows.shadowOf(d).getTitle().toString());
        Core core = Core.instance();
        assertNotNull(core);
        assertEquals("polza:qwen/qwen3.5-9b@polza", core.geminiConfig().fastModel);
        assertEquals("polza:google/gemini-3.1-flash-lite@google-ai-studio/flex,google-ai-studio", core.geminiConfig().smartModel);
        assertEquals("polza:ai-sage/gigaam-v3", core.geminiConfig().audioModel);
        assertEquals("AIza-old", core.geminiConfig().geminiKey);
        assertEquals("", core.geminiConfig().thinking);
        assertEquals("Polza", core.missingKey());
        core.brain.retryDelayMs = 10;
        core.prefs.edit().putString(Core.K_POLZA_KEY, "pza_test").putString(Core.K_ABOUT, "Работаю менеджером.")
                .putString(Core.K_POLZA_URL, "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1").apply();
        core.reloadPrefs();
        assertNull(core.missingKey());

        // the chat page: from the app; GET answered here, POST through the bridge; Gemini answers the message
        WebView web = (WebView) Shadows.shadowOf(a).getContentView();
        assertEquals("https://secretary.local/app", Shadows.shadowOf(web).getLastLoadedUrl());
        WebResourceResponse page = Shadows.shadowOf(web).getWebViewClient().shouldInterceptRequest(web, get("https://secretary.local/app"));
        String html = read(page.getData());
        assertTrue(html.contains("<title>Секретарь</title>") && html.contains("native.post"));
        answers.add(polza("  ```json\n{\"reply\": \"Завтра свободно.\", \"actions\": [{\"type\": \"add_reminder\", \"text\": \"Позвонить в банк\", \"at\": \""
                + SecUtil.now().plus(Duration.ofHours(1)).toString() + "\"}]}\n```"));
        Object bridge = Shadows.shadowOf(web).getJavascriptInterface("Android");
        String r = (String) bridge.getClass().getMethod("post", String.class, String.class).invoke(bridge, "/api/message", "{\"text\": \"что у меня завтра?\"}");
        assertTrue(r, r.contains("\"ok\":true"));
        waitFor("Qwen's answer in the chat", () -> core.sec.db.chatTail(5).stream().anyMatch(m -> m.text("html").contains("Завтра свободно.")));
        String q = asked.get(asked.size() - 1);
        assertTrue("the conversation: Gemini Flash-Lite via Polza, Google's flex line first: " + q.substring(0, 300),
                q.startsWith("/api/v1/chat/completions ") && q.contains("\"model\":\"google/gemini-3.1-flash-lite\"")
                && q.contains("\"provider\":{\"only\":[\"google-ai-studio/flex\",\"google-ai-studio\"],\"order\":[\"google-ai-studio/flex\",\"google-ai-studio\"],\"allow_fallbacks\":true}")
                && !q.contains("response_format"));
        assertTrue("the context and the owner's profile sent", q.contains("Расписание на 7 дней") && q.contains("Работаю менеджером."));
        assertTrue(core.sec.db.chatTail(5).stream().anyMatch(m -> m.text("html").contains("Напомню")));
        WebResourceResponse msgs = Shadows.shadowOf(web).getWebViewClient().shouldInterceptRequest(web,
                get("https://secretary.local/api/messages?after=0&wait=0"));
        assertTrue(read(msgs.getData()).contains("Завтра свободно."));

        // a voice message: heard by GigaAM via Polza, answered by Qwen
        answers.add("{\"text\":\"что у меня завтра\"}");
        answers.add(polza("{\"reply\": \"Завтра в 10 созвон.\", \"actions\": []}"));
        core.voice(new byte[2000], "audio/aac");
        assertTrue(asked.stream().anyMatch(x -> x.startsWith("/api/v1/audio/transcriptions ") && x.contains("\"model\":\"ai-sage/gigaam-v3\"")
                && x.contains("data:audio/aac;base64,")));
        waitFor("the voice answered", () -> core.sec.db.chatTail(5).stream().anyMatch(m -> m.text("html").contains("Завтра в 10 созвон.")));
        assertTrue(core.sec.db.chatTail(5).stream().anyMatch(m -> m.text("html").equals("🎙 <i>что у меня завтра</i>")));

        // the notification reader: a Telegram chat into the secretary; in «Тишина» Qwen says urgent → shown with sound
        assertNotNull(Listener.setFocus(app, true));
        Listener l = Robolectric.setupService(Listener.class);
        l.onListenerConnected();
        java.lang.reflect.Field f = Listener.class.getDeclaredField("sender");
        f.setAccessible(true);
        Notification n = new Notification.Builder(app, "x").setContentTitle("Олег").setContentText("Ты где? Мы уже у входа")
                .setSmallIcon(android.R.drawable.sym_def_app_icon).build();
        Bundle m = new Bundle();
        m.putCharSequence("sender", "Олег");
        m.putCharSequence("text", "Ты где? Мы уже у входа");
        m.putLong("time", System.currentTimeMillis());
        n.extras.putParcelableArray("android.messages", new Bundle[]{m});
        answers.add(polza("{\"items\": [{\"i\": 0, \"level\": \"urgent\"}]}"));
        l.onNotificationPosted(new StatusBarNotification("org.telegram.messenger", "org.telegram.messenger", 7, null, 10123, 0, n,
                Process.myUserHandle(), null, System.currentTimeMillis()));
        Handler h = (Handler) f.get(l);
        Shadows.shadowOf(h.getLooper()).idleFor(Duration.ofSeconds(2));
        waitFor("stored", () -> core.sec.db.q("SELECT * FROM phone_msgs").size() == 1);
        Row pm = core.sec.db.q("SELECT * FROM phone_msgs").get(0);
        assertEquals("Олег", pm.text("sender"));
        waitFor("shown with sound by the secretary", () -> titled(snm, "Олег") != null);
        assertTrue("the fast model (Qwen 9B) filtered it", asked.stream().anyMatch(x -> x.startsWith("/api/v1/chat/completions ")
                && x.contains("Олег") && x.contains("фильтр уведомлений") && x.contains("\"model\":\"qwen/qwen3.5-9b\"")
                && x.contains("\"only\":[\"polza\"]")));

        // a call from a messenger in «Тишина»: the secretary rings too — the ringtone, the call screen, the messenger's buttons
        PendingIntent screen = PendingIntent.getActivity(app, 2, new Intent("call.screen"), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent answer = PendingIntent.getActivity(app, 3, new Intent("call.answer"), PendingIntent.FLAG_IMMUTABLE);
        Notification call = new Notification.Builder(app, "x").setContentTitle("Анна").setContentText("Входящий звонок")
                .setSmallIcon(android.R.drawable.sym_def_app_icon).setCategory(Notification.CATEGORY_CALL).setOngoing(true)
                .setFullScreenIntent(screen, true)
                .addAction(new Notification.Action.Builder(null, "Ответить", answer).build())
                .addAction(new Notification.Action.Builder(null, "Отклонить", answer).build()).build();
        StatusBarNotification callSbn = new StatusBarNotification("org.telegram.messenger", "org.telegram.messenger", 9, null,
                10123, 0, call, Process.myUserHandle(), null, System.currentTimeMillis());
        l.onNotificationPosted(callSbn);
        Notification ring = titled(snm, "Анна");
        assertNotNull("a messenger's call rings in Тишина", ring);
        assertTrue("insistent, a call, its screen and buttons", (ring.flags & Notification.FLAG_INSISTENT) != 0
                && Notification.CATEGORY_CALL.equals(ring.category) && ring.fullScreenIntent == screen
                && ring.actions.length == 2 && "Ответить".equals(ring.actions[0].title.toString())
                && String.valueOf(ring.extras.getCharSequence(Notification.EXTRA_TEXT)).startsWith("Звонок · "));
        assertEquals(Listener.callChannel(app), ring.getChannelId());
        int shown = snm.size();
        l.onNotificationPosted(callSbn); // the messenger updates its call notification — still one ring, not restarted
        assertEquals(shown, snm.size());
        assertSame("not posted again", ring, titled(snm, "Анна"));
        NotificationChannel calls = nm.getNotificationChannel(Listener.callChannel(app));
        assertTrue("the «Звонки» channel: through «Не беспокоить», the ringtone",
                calls.canBypassDnd() && calls.getAudioAttributes().getUsage() == AudioAttributes.USAGE_NOTIFICATION_RINGTONE
                        && nm.getNotificationChannel(Listener.alertChannel(app)) != null);
        // answered: the same notification turns into «идёт разговор» — the ringing stops
        Notification talk = new Notification.Builder(app, "x").setContentTitle("Анна").setContentText("Идёт разговор")
                .setSmallIcon(android.R.drawable.sym_def_app_icon).setCategory(Notification.CATEGORY_CALL).setOngoing(true).build();
        l.onNotificationPosted(new StatusBarNotification("org.telegram.messenger", "org.telegram.messenger", 9, null,
                10123, 0, talk, Process.myUserHandle(), null, System.currentTimeMillis()));
        assertNull("answered — silent", titled(snm, "Анна"));
        // rings again; declined or missed (the notification gone) — silent
        l.onNotificationPosted(callSbn);
        assertNotNull(titled(snm, "Анна"));
        l.onNotificationRemoved(callSbn, null, NotificationListenerService.REASON_APP_CANCEL);
        assertNull("the call over — silent", titled(snm, "Анна"));
        // the phone's own calls «Не беспокоить» lets through itself — not a second ring
        Shadows.shadowOf(app.getSystemService(TelecomManager.class)).setDefaultDialerPackage("com.google.android.dialer");
        l.onNotificationPosted(new StatusBarNotification("com.google.android.dialer", "com.google.android.dialer", 9, null,
                10123, 0, call, Process.myUserHandle(), null, System.currentTimeMillis()));
        assertNull("the phone's call — not rung twice", titled(snm, "Анна"));
        assertNotNull(Listener.setFocus(app, false));
        l.onNotificationPosted(callSbn);
        assertNull("no Тишина — the messenger rings itself", titled(snm, "Анна"));

        // «Сделал?» at unlock
        long task = core.sec.tasks.add("Забрать посылку", null)[0];
        Tasks.askNext(app);
        waitFor("«Сделал?»", () -> titled(snm, "Сделал?") != null);
        assertEquals("Забрать посылку", String.valueOf(titled(snm, "Сделал?").extras.getCharSequence(Notification.EXTRA_TEXT)));

        // the reminder Qwen set: an exact alarm (or a digest's, if one comes sooner)
        java.time.Instant due = core.nextDue();
        core.scheduleAlarm();
        ShadowAlarmManager.ScheduledAlarm next = Shadows.shadowOf(app.getSystemService(AlarmManager.class)).getNextScheduledAlarm();
        assertNotNull(next);
        assertEquals(due.toEpochMilli() + 1000, next.getTriggerAtMs());
        assertTrue(due.isBefore(SecUtil.now().plus(Duration.ofHours(1)).plusSeconds(1)));

        // «Нейросеть»: Qwen's calls with their cost in rubles, as Polza said it
        String usage = core.api.handle("/api/view?name=usage", null).json;
        assertTrue(usage, usage.contains("google/gemini-3.1-flash-lite@google-ai-studio/flex,google-ai-studio") && usage.contains(" ₽") && !usage.contains("$")
                && usage.contains("ai-sage/gigaam-v3"));
        l.onDestroy();
        server.stop(0);
    }
}
