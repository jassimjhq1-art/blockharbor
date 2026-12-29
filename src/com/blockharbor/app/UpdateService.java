package com.blockharbor.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;

final class UpdateService {
    static final long APK_LIMIT = 150L * 1024 * 1024;
    static final int MANIFEST_LIMIT = 64 * 1024;
    private final Context context;

    UpdateService(Context context) { this.context = context; }

    static URL https(String source) throws IOException {
        URL url = new URL(source);
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost().isEmpty()
                || url.getUserInfo() != null || url.getRef() != null) {
            throw new IOException("HTTPS required");
        }
        return url;
    }

    private static HttpsURLConnection connect(URL url) throws IOException {
        for (int attempt = 0; attempt < 5; attempt++) {
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(20000);
            connection.setRequestProperty("User-Agent", "BlockHarbor-Android-Updater");
            int code = connection.getResponseCode();
            if (code == 200) return connection;
            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (code < 300 || code >= 400 || location == null) throw new IOException("HTTP " + code);
            url = https(new URL(url, location).toString());
        }
        throw new IOException("Redirect limit");
    }

    static final class Release {
        final long code;
        final String name, notes, sha256;
        final URL apk;
        Release(JSONObject json) throws Exception {
            code = json.getLong("versionCode");
            name = json.getString("versionName");
            notes = json.optString("notes", "");
            apk = https(json.getString("apkUrl"));
            sha256 = json.getString("sha256");
            if (code < 1 || name.isEmpty() || name.length() > 60 || notes.length() > 4000
                    || !sha256.matches("(?i)[a-f0-9]{64}")) throw new IOException("Invalid release");
        }
    }

    Release check(String feed) throws Exception {
        HttpsURLConnection connection = connect(https(feed));
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            copy(input, output, MANIFEST_LIMIT, null);
            return new Release(new JSONObject(output.toString(StandardCharsets.UTF_8.name())));
        } finally {
            connection.disconnect();
        }
    }

    File download(Release release) throws Exception {
        HttpsURLConnection connection = connect(release.apk);
        try (InputStream input = connection.getInputStream()) {
            return stage(input, release);
        } finally {
            connection.disconnect();
        }
    }

    File stage(InputStream input, Release release) throws Exception {
        File temp = File.createTempFile("blockharbor-", ".apk", context.getCacheDir());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (OutputStream output = new FileOutputStream(temp)) {
                copy(input, output, APK_LIMIT, digest);
            }
            if (release != null && !release.sha256.equalsIgnoreCase(hex(digest.digest())))
                throw new IOException("Checksum mismatch");
            PackageInfo candidate = verify(temp);
            if (release != null && candidate.getLongVersionCode() != release.code)
                throw new IOException("Version mismatch");
            File staged = new File(context.getCacheDir(), UpdateFileProvider.NAME);
            // The rename publishes only a fully validated file in the same directory.
            android.system.Os.rename(temp.getAbsolutePath(), staged.getAbsolutePath());
            return staged;
        } finally {
            temp.delete();
        }
    }

    PackageInfo verify(File file) throws Exception {
        PackageManager manager = context.getPackageManager();
        int flags = PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo old = manager.getPackageInfo(context.getPackageName(), flags);
        PackageInfo candidate = manager.getPackageArchiveInfo(file.getAbsolutePath(), flags);
        if (candidate == null || !old.packageName.equals(candidate.packageName)
                || candidate.getLongVersionCode() <= old.getLongVersionCode()
                || candidate.signingInfo == null || old.signingInfo == null)
            throw new IOException("Wrong package or version");
        Signature[] oldSigners = old.signingInfo.getApkContentsSigners();
        Signature[] newSigners = candidate.signingInfo.getApkContentsSigners();
        if (oldSigners.length == 0 || oldSigners.length != newSigners.length
                || !Arrays.asList(oldSigners).containsAll(Arrays.asList(newSigners)))
            throw new IOException("Certificate mismatch");
        return candidate;
    }

    private static void copy(InputStream input, OutputStream output, long limit,
                             MessageDigest digest) throws IOException {
        byte[] buffer = new byte[16384];
        long total = 0;
        for (int count; (count = input.read(buffer)) != -1;) {
            total += count;
            if (total > limit) throw new IOException("File too large");
            output.write(buffer, 0, count);
            if (digest != null) digest.update(buffer, 0, count);
        }
        if (total == 0) throw new IOException("Empty file");
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
