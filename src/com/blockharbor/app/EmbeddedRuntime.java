package com.blockharbor.app;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import org.tukaani.xz.XZInputStream;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class EmbeddedRuntime {
    private static final String BASE = "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/";
    private final Context context;

    EmbeddedRuntime(Context context) { this.context = context; }

    File prepare(int major) throws Exception {
        boolean arm64 = Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a");
        String arch = arm64 ? "arm64" : "x86_64";
        String digest;
        if (major == 25 && arm64) digest = "d3eb7afe2240c26728a1bb440502c5f18ac3883e932d202dd7f0c9bcbbce4c37";
        else if (major == 25) digest = "7fca862ee1b2d5fe23cd9c9c3d9b7ad3c241947ad1a6cc9464ef2e674867105d";
        else if (major == 21 && arm64) digest = "8d41ec401ee59f7722df60ed991f81ad146e130452804bfdd8a05d3436f7bbfe";
        else if (major == 21) digest = "cb88723961f5f9ad63afa1f212eb199816c27cabfd7dc66567bde1d8fb69713b";
        else throw new IOException("نسخة Java المطلوبة غير متاحة لمعالج الجهاز.");
        File parent = new File(context.getFilesDir(), "runtime");
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("تعذّر إنشاء مجلد Java.");
        File ready = new File(parent, "java-" + major + "-" + digest.substring(0, 12));
        if (new File(ready, "lib/modules").isFile()) return ready;
        File archive = File.createTempFile("java-runtime-", ".tar.xz", parent);
        File staging = new File(archive.getAbsolutePath() + ".d");
        try {
            HostDownloads.download(archive, BASE + "download_jre" + major + "/jre" + major
                + "-android-" + arch + ".tar.xz", "SHA-256", digest, 110L * 1024 * 1024);
            if (!staging.mkdir()) throw new IOException("تعذّر تجهيز Java.");
            try (InputStream input = new XZInputStream(new BufferedInputStream(new FileInputStream(archive)), 128 * 1024)) {
                unpack(input, staging);
            }
            if (!new File(staging, "lib/modules").isFile() || !new File(staging, "lib/server/libjvm.so").isFile())
                throw new IOException("حزمة Java ناقصة.");
            Os.rename(staging.getAbsolutePath(), ready.getAbsolutePath());
            return ready;
        } finally {
            archive.delete();
            remove(staging);
        }
    }

    static void unpack(InputStream input, File root) throws Exception {
        byte[] header = new byte[512];
        byte[] buffer = new byte[65536];
        long total = 0;
        while (true) {
            readFully(input, header, header.length);
            if (header[0] == 0) break;
            String name = string(header, 0, 100).replaceFirst("^\\./", "");
            String prefix = string(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            long length = Long.parseLong(string(header, 124, 12).trim(), 8);
            long padding = (512 - length % 512) % 512;
            if (length < 0 || (total += length) > 600L * 1024 * 1024)
                throw new IOException("حزمة Java أكبر من الحد.");
            if (name.isEmpty() || name.equals(".") || name.startsWith("legal/") || "legal".equals(name)) {
                discard(input, length + padding, buffer);
                continue;
            }
            File output = new File(root, name);
            if (name.startsWith("/") || !output.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator))
                throw new IOException("مسار غير صالح في حزمة Java.");
            File parent = output.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("تعذّر تجهيز مجلد Java.");
            switch (header[156]) {
                case '5':
                    if (!output.isDirectory() && !output.mkdirs()) throw new IOException("تعذّر تجهيز مجلد Java.");
                    discard(input, length, buffer);
                    break;
                case '2':
                    String target = string(header, 157, 100);
                    if (target.startsWith("/") || !new File(parent, target).getCanonicalPath()
                            .startsWith(root.getCanonicalPath() + File.separator)) throw new IOException("رابط غير صالح في حزمة Java.");
                    Os.symlink(target, output.getAbsolutePath());
                    discard(input, length, buffer);
                    break;
                case 0:
                case '0':
                    try (OutputStream file = new FileOutputStream(output)) {
                        for (long remaining = length; remaining > 0;) {
                            int size = (int)Math.min(buffer.length, remaining);
                            readFully(input, buffer, size);
                            file.write(buffer, 0, size);
                            remaining -= size;
                        }
                    }
                    break;
                default: throw new IOException("ملف غير مدعوم في حزمة Java: " + name);
            }
            discard(input, padding, buffer);
        }
    }

    private static String string(byte[] bytes, int offset, int size) {
        int length = 0;
        while (length < size && bytes[offset + length] != 0) length++;
        return new String(bytes, offset, length, StandardCharsets.UTF_8);
    }
    private static void readFully(InputStream input, byte[] bytes, int size) throws IOException {
        for (int pos = 0; pos < size;) {
            int n = input.read(bytes, pos, size - pos);
            if (n == -1) throw new EOFException("حزمة Java غير مكتملة.");
            pos += n;
        }
    }
    private static void discard(InputStream input, long remaining, byte[] buffer) throws IOException {
        while (remaining > 0) {
            int size = (int)Math.min(buffer.length, remaining);
            readFully(input, buffer, size);
            remaining -= size;
        }
    }
    private static void remove(File path) {
        try {
            if (!java.nio.file.Files.isSymbolicLink(path.toPath()) && path.isDirectory()) {
                File[] children = path.listFiles();
                if (children != null) for (File child : children) remove(child);
            }
            path.delete();
        } catch (SecurityException ignored) {}
    }
}
