package com.blockharbor.app;

import android.system.Os;
import java.io.*;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

final class HostDownloads {
    private static final String MOJANG = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final String FABRIC = "https://meta.fabricmc.net/v2";
    private static final String MODRINTH = "https://api.modrinth.com/v2";
    private static final Set<String> DOMAINS = new HashSet<>(Arrays.asList("piston-meta.mojang.com",
        "piston-data.mojang.com", "launcher.mojang.com", "launchermeta.mojang.com", "fill.papermc.io",
        "fill-data.papermc.io", "meta.fabricmc.net", "api.modrinth.com", "cdn.modrinth.com",
        "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com", "repo.maven.apache.org"));

    static JSONObject versionMeta(String version) throws Exception {
        JSONArray versions = object(MOJANG).getJSONArray("versions");
        for (int i = 0; i < versions.length(); i++) {
            JSONObject item = versions.getJSONObject(i);
            if (version.equals(item.getString("id"))) return object(item.getString("url"));
        }
        throw new IOException("ما حصلت هذا الإصدار في فهرس Mojang.");
    }

    static File server(File root, String version, String loader, JSONObject meta) throws Exception {
        if ("Vanilla".equals(loader)) {
            JSONObject artifact = meta.getJSONObject("downloads").optJSONObject("server");
            if (artifact == null) throw new IOException("هذا الإصدار ما له ملف سيرفر رسمي.");
            File jar = new File(root, "vanilla-" + version + ".jar");
            download(jar, artifact.getString("url"), "SHA-1", artifact.getString("sha1"), 260L << 20);
            return jar;
        }
        if ("Paper".equals(loader)) {
            JSONArray builds = array("https://fill.papermc.io/v3/projects/paper/versions/" + version + "/builds");
            JSONObject best = null;
            for (int i = 0; i < builds.length(); i++) {
                JSONObject build = builds.getJSONObject(i);
                if (!"STABLE".equals(build.optString("channel"))) continue;
                if (best == null || build.getInt("id") > best.getInt("id")) best = build;
            }
            if (best == null) throw new IOException("ما حصلت إصدار Paper مستقر لهذا الإصدار.");
            JSONObject artifact = best.getJSONObject("downloads").getJSONObject("server:default");
            File jar = new File(root, "paper-" + version + "-" + best.getInt("id") + ".jar");
            download(jar, artifact.getString("url"), "SHA-256", artifact.getJSONObject("checksums").getString("sha256"), 260L << 20);
            return jar;
        }
        String loaderVersion = stableFabric(array(FABRIC + "/versions/loader/" + version), true);
        String installer = stableFabric(array(FABRIC + "/versions/installer"), false);
        File jar = new File(root, "fabric-" + version + "-" + loaderVersion + "-" + installer + ".jar");
        if (!jar.isFile()) download(jar, FABRIC + "/versions/loader/" + version + "/" +
            loaderVersion + "/" + installer + "/server/jar", null, null, 260L << 20);
        return jar;
    }

    static File jna(File root, JSONObject metadata, boolean arm64) throws Exception {
        JSONArray libraries = metadata.optJSONArray("libraries");
        if (libraries == null) return null;
        String version = null;
        for (int i = 0; i < libraries.length(); i++) {
            String dependency = libraries.getJSONObject(i).optString("name");
            if (dependency.startsWith("net.java.dev.jna:jna:")) { version = dependency.substring("net.java.dev.jna:jna:".length()); break; }
        }
        if (version == null || !version.matches("[0-9]+(?:\\.[0-9]+){1,3}")) return null;
        String arch = arm64 ? "arm64-v8a" : "x86_64";
        File directory = new File(root, "jna-" + version + "-" + arch);
        File nativeFile = new File(directory, "libjnidispatch.so");
        if (nativeFile.isFile() && nativeFile.length() > 0) return directory;
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("تعذّر تجهيز مكتبة Android للسيرفر.");
        String source = "https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/" + version + "/jna-" + version + ".aar";
        String hash = json(source + ".sha1").trim();
        if (!hash.matches("(?i)[a-f0-9]{40}")) throw new IOException("تعذّر التحقق من مكتبة Android.");
        File archive = File.createTempFile("jna-", ".aar", directory);
        File temporary = File.createTempFile("jna-", ".part", directory);
        try {
            download(archive, source, "SHA-1", hash, 16L << 20);
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(archive)) {
                java.util.zip.ZipEntry entry = zip.getEntry("jni/" + arch + "/libjnidispatch.so");
                if (entry == null) throw new IOException("ما حصلت مكتبة السيرفر الخاصة بمعالج الهاتف.");
                try (InputStream input = zip.getInputStream(entry); OutputStream output = new FileOutputStream(temporary)) {
                    copy(input, output, 8L << 20, null);
                }
            }
            Os.rename(temporary.getAbsolutePath(), nativeFile.getAbsolutePath());
        } finally {
            archive.delete();
            temporary.delete();
        }
        return directory;
    }

    private static String stableFabric(JSONArray builds, boolean nested) throws Exception {
        for (int i = 0; i < builds.length(); i++) {
            JSONObject item = builds.getJSONObject(i);
            if (nested) item = item.getJSONObject("loader");
            String version = item.getString("version");
            if (item.optBoolean("stable") && version.matches("[a-zA-Z0-9._+-]{1,48}")) return version;
        }
        throw new IOException("ما حصلت Fabric مستقر لهذا الإصدار.");
    }

    static void addons(File root, JSONArray choices, String version, String loader) throws Exception {
        if ("Vanilla".equals(loader)) return;
        File destination = new File(root, "Paper".equals(loader) ? "plugins" : "mods");
        if (!destination.isDirectory() && !destination.mkdirs()) throw new IOException("تعذّر إنشاء مجلد الإضافات.");
        File tracking = new File(root, "blockharbor-" + destination.getName() + ".json");
        Map<String, String> projects = new HashMap<>();
        Map<String, JSONObject> files = new LinkedHashMap<>();
        if (choices != null) for (int i = 0; i < choices.length(); i++)
            addon(choices.getJSONObject(i).getString("versionId"), version, loader.toLowerCase(Locale.ROOT), projects, files);
        for (Map.Entry<String, JSONObject> entry : files.entrySet()) {
            JSONObject artifact = entry.getValue();
            download(new File(destination, entry.getKey()), artifact.getString("url"), "SHA-512",
                artifact.getJSONObject("hashes").getString("sha512"), 260L << 20);
        }
        if (tracking.isFile()) {
            JSONArray old = new JSONArray(new String(java.nio.file.Files.readAllBytes(tracking.toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < old.length(); i++) {
                String name = old.getString(i);
                if (jarName(name) && !files.containsKey(name)) new File(destination, name).delete();
            }
        }
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(tracking), StandardCharsets.UTF_8)) {
            writer.write(new JSONArray(files.keySet()).toString());
        }
    }

    private static void addon(String id, String version, String loader, Map<String, String> projects,
                              Map<String, JSONObject> files) throws Exception {
        if (!id.matches("[A-Za-z0-9]{1,48}") || projects.size() >= 60)
            throw new IOException("معرّف إضافة غير صالح أو إضافات كثيرة.");
        JSONObject info = object(MODRINTH + "/version/" + id);
        String project = info.getString("project_id");
        if (projects.containsKey(project)) {
            if (!id.equals(projects.get(project))) throw new IOException("تعارض بين إصدارات الإضافات.");
            return;
        }
        if (!contains(info.getJSONArray("loaders"), loader) || !contains(info.getJSONArray("game_versions"), version))
            throw new IOException("إحدى الإضافات غير متوافقة مع هذا الإصدار.");
        projects.put(project, id);
        JSONArray list = info.getJSONArray("files");
        JSONObject selected = null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject file = list.getJSONObject(i);
            if (jarName(file.optString("filename")) && (selected == null || file.optBoolean("primary"))) selected = file;
        }
        if (selected == null) throw new IOException("ما حصلت ملف JAR صالح للإضافة.");
        String name = selected.getString("filename");
        if (files.containsKey(name) && !files.get(name).getString("url").equals(selected.getString("url")))
            throw new IOException("إضافتان مختلفتان لهما نفس اسم الملف.");
        files.put(name, selected);
        JSONArray dependencies = info.optJSONArray("dependencies");
        if (dependencies == null) return;
        for (int i = 0; i < dependencies.length(); i++) {
            JSONObject dependency = dependencies.getJSONObject(i);
            if (!"required".equals(dependency.getString("dependency_type"))) continue;
            String required = dependency.isNull("version_id") ? "" : dependency.optString("version_id");
            String requiredProject = dependency.optString("project_id");
            if (required.isEmpty() && requiredProject.matches("[A-Za-z0-9]{1,48}")) {
                if (projects.containsKey(requiredProject)) continue;
                String query = "?loaders=" + URLEncoder.encode(new JSONArray(Collections.singleton(loader)).toString(), "UTF-8")
                    + "&game_versions=" + URLEncoder.encode(new JSONArray(Collections.singleton(version)).toString(), "UTF-8");
                JSONArray options = array(MODRINTH + "/project/" + requiredProject + "/version" + query);
                for (int j = 0; j < options.length(); j++) {
                    JSONObject candidate = options.getJSONObject(j);
                    if (required.isEmpty() || "release".equals(candidate.optString("version_type"))) required = candidate.getString("id");
                    if ("release".equals(candidate.optString("version_type"))) break;
                }
            }
            if (required.isEmpty()) throw new IOException("تعذّر العثور على إحدى الاعتماديات.");
            addon(required, version, loader, projects, files);
        }
    }

    private static boolean jarName(String value) {
        return value.endsWith(".jar") && value.length() <= 180 && !value.contains("/") && !value.contains("\\")
            && !value.chars().anyMatch(c -> c < 32);
    }
    private static boolean contains(JSONArray values, String value) {
        for (int i = 0; i < values.length(); i++) if (value.equals(values.optString(i))) return true;
        return false;
    }
    private static JSONObject object(String url) throws Exception { return new JSONObject(json(url)); }
    private static JSONArray array(String url) throws Exception { return new JSONArray(json(url)); }

    private static String json(String url) throws Exception {
        HttpsURLConnection connection = open(url);
        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            copy(input, output, 12L << 20, null);
            return output.toString("UTF-8");
        } finally { connection.disconnect(); }
    }

    static void download(File destination, String url, String algorithm, String expected, long limit) throws Exception {
        if (expected != null && destination.isFile() && destination.length() > 0) {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            try (InputStream input = new FileInputStream(destination)) { copy(input, null, limit, digest); }
            if (expected.equalsIgnoreCase(hex(digest.digest()))) return;
        }
        File temporary = File.createTempFile("download-", ".part", destination.getParentFile());
        try {
            MessageDigest digest = algorithm == null ? null : MessageDigest.getInstance(algorithm);
            HttpsURLConnection connection = open(url);
            try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(temporary)) {
                copy(input, output, limit, digest);
            } finally { connection.disconnect(); }
            if (expected != null && !expected.equalsIgnoreCase(hex(digest.digest()))) throw new IOException("فشل التحقق من الملف المحمّل.");
            Os.rename(temporary.getAbsolutePath(), destination.getAbsolutePath());
        } finally { temporary.delete(); }
    }

    private static HttpsURLConnection open(String address) throws Exception {
        URL url = new URL(address);
        for (int redirects = 0; redirects < 6; redirects++) {
            if (!"https".equals(url.getProtocol()) || !DOMAINS.contains(url.getHost()) || url.getUserInfo() != null)
                throw new IOException("مصدر تنزيل غير مدعوم.");
            HttpsURLConnection connection = (HttpsURLConnection)url.openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(45000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "BlockHarbor/1.2.0 (https://chatgpt.com/)");
            int code = connection.getResponseCode();
            if (code == 200) return connection;
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (code < 300 || code >= 400 || location == null) throw new IOException("تعذّر تنزيل الملف (HTTP " + code + ").");
            url = new URL(url, location);
        }
        throw new IOException("تحويلات تنزيل كثيرة.");
    }

    private static void copy(InputStream input, OutputStream output, long remaining, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[65536];
        long before = remaining;
        for (int n; (n = input.read(buffer)) != -1;) {
            remaining -= n;
            if (remaining < 0) throw new IOException("الملف أكبر من الحد.");
            if (output != null) output.write(buffer, 0, n);
            if (digest != null) digest.update(buffer, 0, n);
        }
        if (before == remaining) throw new EOFException("ملف التنزيل فاضي.");
    }

    private static String hex(byte[] data) {
        StringBuilder result = new StringBuilder(data.length * 2);
        for (byte value : data) result.append(String.format(Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
