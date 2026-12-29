package com.blockharbor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import org.json.JSONObject;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class LocalHostService extends Service {
    static final String START = "com.blockharbor.app.START_SERVER";
    static final String STOP = "com.blockharbor.app.STOP_SERVER";
    private static final String CHANNEL = "blockharbor-server";
    private static final int NOTIFICATION_ID = 1200;
    private static final Map<String, Status> statuses = new HashMap<>();
    private volatile Process running;
    private volatile String instance;
    private volatile boolean stopping;
    private Thread worker;

    @Override public IBinder onBind(Intent intent) { return null; }

    static synchronized Status status(String id) {
        Status status = statuses.get(id);
        return status != null ? status : new Status("stopped", "متوقف", 0);
    }

    private static synchronized void publish(String id, Status status) { statuses.put(id, status); }

    static final class Status {
        final String state, detail;
        final int port;
        Status(String state, String detail, int port) { this.state=state;this.detail=detail;this.port=port; }
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "سيرفر Minecraft", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(startId); return START_NOT_STICKY; }
        String id = intent.getStringExtra("id");
        if (STOP.equals(intent.getAction())) {
            if (id != null && id.equals(instance)) requestStop();
            if (instance == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (id == null || !id.matches("[a-z0-9-]{1,64}")) { stopSelf(startId); return START_NOT_STICKY; }
        if (instance != null) {
            if (!instance.equals(id)) publish(id, new Status("error", "أوقف السيرفر الحالي قبل تشغيل سيرفر ثاني.", 0));
            return START_NOT_STICKY;
        }
        instance = id;
        stopping = false;
        startForeground(NOTIFICATION_ID, notification(id, "جاري تجهيز السيرفر…"));
        setState(id, "starting", "جاري تجهيز السيرفر…", 0);
        String raw = intent.getStringExtra("config");
        String supplied = intent.getStringExtra("localJar");
        worker = new Thread(() -> launch(id, raw, supplied), "blockharbor-minecraft");
        worker.start();
        return START_NOT_STICKY;
    }

    private Notification notification(String id, String message) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
            new Intent(this, LocalHostService.class).setAction(STOP).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Block Harbor").setContentText(message).setOngoing(true)
            .setContentIntent(open).addAction(new Notification.Action.Builder(null, "إيقاف", stop).build()).build();
    }

    private void setState(String id, String state, String detail, int port) {
        publish(id, new Status(state, detail, port));
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, notification(id, detail));
    }
    private void progress(String id, String detail, int port) throws InterruptedException {
        if (stopping) throw new InterruptedException();
        setState(id, "starting", detail, port);
    }

    private void launch(String id, String raw, String supplied) {
        File root = new File(getFilesDir(), "servers/" + id);
        int port = 0;
        try {
            JSONObject config = new JSONObject(raw);
            String version = config.getString("version"), loader = config.getString("loader");
            String gameMode = config.getString("mode"), difficulty = config.getString("difficulty");
            int ram = config.getInt("ram"), players = config.getInt("players");
            port = config.optInt("port", 25565);
            if (!version.matches("[a-zA-Z0-9+._-]{1,48}") || version.equals(".") || version.equals("..")
                    || !loader.matches("Vanilla|Paper|Fabric") || ram < 1 || ram > 16
                    || players < 1 || players > 200 || port < 1024 || port > 65535
                    || !gameMode.matches("survival|creative|adventure") || !difficulty.matches("peaceful|easy|normal|hard"))
                throw new IOException("إعدادات السيرفر غير صالحة.");
            if (inUse(port)) throw new IOException("منفذ " + port + " مشغول.");
            if (!root.isDirectory() && !root.mkdirs()) throw new IOException("تعذّر إنشاء مجلد السيرفر.");

            progress(id, "جاري التحقق من إصدار Minecraft…", port);
            JSONObject metadata = HostDownloads.versionMeta(version);
            JSONObject javaVersion = metadata.optJSONObject("javaVersion");
            int required = javaVersion == null ? 17 : javaVersion.optInt("majorVersion", 17);
            int major = 25;
            if (required > major) throw new IOException("هذا الإصدار يحتاج Java " + required + ".");
            progress(id, "جاري تجهيز Java على الهاتف…", port);
            File runtime = new EmbeddedRuntime(this).prepare(major);

            progress(id, "جاري تجهيز ملفات السيرفر…", port);
            File jar;
            if (supplied != null) {
                jar = new File(root, "custom-server.jar");
                File partial = new File(root, "custom-server.part");
                try (InputStream input = getContentResolver().openInputStream(android.net.Uri.parse(supplied));
                     OutputStream output = new FileOutputStream(partial)) {
                    if (input == null) throw new IOException("ملف السيرفر ما عاد موجود.");
                    byte[] buf = new byte[65536];
                    long size = 0;
                    for (int n; (n = input.read(buf)) != -1;) {
                        size += n;
                        if (size > (260L << 20)) throw new IOException("ملف السيرفر أكبر من الحد.");
                        output.write(buf, 0, n);
                    }
                    if (size == 0) throw new IOException("ملف السيرفر فاضي.");
                }
                android.system.Os.rename(partial.getAbsolutePath(), jar.getAbsolutePath());
            } else jar = HostDownloads.server(root, version, loader, metadata);
            progress(id, "جاري تجهيز الإضافات والعالم…", port);
            HostDownloads.addons(root, config.optJSONArray("mods"), version, loader);
            boolean arm64 = java.util.Arrays.asList(android.os.Build.SUPPORTED_ABIS).contains("arm64-v8a");
            File jna = HostDownloads.jna(root, metadata, arm64);
            configure(root, config, port);

            File executable = new File(getApplicationInfo().nativeLibraryDir, "libbhjava.so");
            File temp = new File(root, "tmp");
            if (!temp.isDirectory() && !temp.mkdirs()) throw new IOException("تعذّر تجهيز مجلد السيرفر المؤقت.");
            List<String> command = new ArrayList<>(Arrays.asList(executable.getAbsolutePath(),
                "-Xms256M", "-Xmx" + ram + "G", "-Djava.home=" + runtime.getAbsolutePath(),
                "-Djava.io.tmpdir=" + temp.getAbsolutePath(), "-Duser.home=" + root.getAbsolutePath(),
                "-Djava.awt.headless=true", "-Djava.net.preferIPv4Stack=true", "-XX:ActiveProcessorCount=4"));
            if (major >= 25) command.add("--enable-native-access=ALL-UNNAMED");
            if (jna != null) {
                command.add("-Djna.boot.library.path=" + jna.getAbsolutePath());
                command.add("-Djna.nounpack=true");
            }
            command.addAll(Arrays.asList("-jar", jar.getAbsolutePath(), "nogui"));
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(root).redirectErrorStream(true);
            builder.environment().put("TMPDIR", temp.getAbsolutePath());
            builder.environment().put("JAVA_HOME", runtime.getAbsolutePath());
            builder.environment().put("LD_LIBRARY_PATH", new File(runtime, "lib/server").getAbsolutePath() + ":"
                + new File(runtime, "lib").getAbsolutePath() + ":"
                + getApplicationInfo().nativeLibraryDir + ":/system/lib64:/vendor/lib64");
            progress(id, "جاري تشغيل العالم…", port);
            Process process = builder.start();
            running = process;
            if (stopping) sendStop(process);

            String lastError = "";
            try (BufferedReader log = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                 Writer output = new OutputStreamWriter(new FileOutputStream(new File(root, "blockharbor-console.log")), StandardCharsets.UTF_8)) {
                boolean ready = false;
                for (String line; (line = log.readLine()) != null;) {
                    output.write(line);
                    output.write('\n');
                    output.flush();
                    if (!ready && line.contains("Done (") && !stopping) {
                        ready = true;
                        setState(id, "running", "السيرفر شغّال", port);
                    }
                    if (line.contains("Error") || line.contains("Exception") || line.contains("Failed")) lastError = line;
                }
            }
            int code = process.waitFor();
            if (stopping || code == 0) publish(id, new Status("stopped", "السيرفر متوقف", port));
            else publish(id, new Status("error", lastError.isEmpty() ? "خرج السيرفر برمز " + code : lastError, port));
        } catch (InterruptedException ex) {
            publish(id, new Status("stopped", "تم إيقاف التجهيز", port));
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            String detail = ex.getMessage();
            publish(id, new Status(stopping ? "stopped" : "error", stopping ? "السيرفر متوقف" :
                (detail == null ? "تعذّر تشغيل السيرفر." : detail), port));
        } finally {
            Process process = running;
            if (process != null && process.isAlive()) {
                sendStop(process);
                try { if (!process.waitFor(7, TimeUnit.SECONDS)) process.destroy(); }
                catch (InterruptedException ex) { process.destroy(); Thread.currentThread().interrupt(); }
            }
            running = null;
            new android.os.Handler(getMainLooper()).post(() -> {
                instance = null;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private static boolean inUse(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (IOException ignored) { return false; }
    }

    private static void configure(File root, JSONObject config, int port) throws Exception {
        File settings = new File(root, "server.properties");
        Properties values = new Properties();
        if (settings.isFile()) try (InputStream input = new FileInputStream(settings)) { values.load(input); }
        values.setProperty("server-ip", "");
        values.setProperty("server-port", Integer.toString(port));
        values.setProperty("online-mode", "true");
        values.setProperty("enable-rcon", "false");
        values.setProperty("use-native-transport", "false");
        values.setProperty("view-distance", "6");
        values.setProperty("simulation-distance", "4");
        values.setProperty("gamemode", config.getString("mode"));
        values.setProperty("difficulty", config.getString("difficulty"));
        values.setProperty("max-players", Integer.toString(config.getInt("players")));
        values.setProperty("level-seed", config.optString("seed"));
        try (OutputStream output = new FileOutputStream(settings)) { values.store(output, "Managed by Block Harbor"); }
        try (Writer output = new FileWriter(new File(root, "eula.txt"))) { output.write("eula=true\n"); }
    }

    private void requestStop() {
        if (stopping) return;
        stopping = true;
        String id = instance;
        if (id != null) setState(id, "stopping", "جاري الإيقاف وحفظ العالم…", status(id).port);
        Process process = running;
        if (process != null) new Thread(() -> sendStop(process), "blockharbor-stop").start();
    }

    private static void sendStop(Process process) {
        try {
            OutputStream input = process.getOutputStream();
            input.write("stop\n".getBytes(StandardCharsets.UTF_8));
            input.flush();
        } catch (IOException ignored) {}
    }

    @Override public void onDestroy() {
        stopping = true;
        Process process = running;
        if (process != null) sendStop(process);
        super.onDestroy();
    }
}
