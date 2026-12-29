package com.blockharbor.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.widget.Toast;
import java.net.Inet4Address;
import org.json.JSONObject;

final class LocalServer {
    private final Activity activity;
    LocalServer(Activity activity) { this.activity = activity; }

    void rememberFile(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) return;
        try (android.database.Cursor row = activity.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (row == null || !row.moveToFirst()) return;
            String key = row.getString(0) + ":" + row.getLong(1);
            activity.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.getSharedPreferences("host-files", Context.MODE_PRIVATE).edit().putString(key, uri.toString()).apply();
        } catch (RuntimeException ignored) {}
    }

    String status(String id) {
        LocalHostService.Status state = LocalHostService.status(id);
        JSONObject json = new JSONObject();
        try {
            json.put("state", state.state);
            json.put("detail", state.detail);
            if ("running".equals(state.state)) {
                String ip = localAddress();
                json.put("address", ip.isEmpty() ? "127.0.0.1:" + state.port : ip + ":" + state.port);
            }
        } catch (org.json.JSONException ignored) {}
        return json.toString();
    }

    void action(String action, String id, String rawConfig) {
        if (!id.matches("[a-z0-9-]{1,64}") || rawConfig.length() > 90000) return;
        Intent request = new Intent(activity, LocalHostService.class).putExtra("id", id);
        try {
            if ("stop".equals(action)) {
                if (!LocalHostService.status(id).state.matches("starting|running|stopping")) return;
                activity.startService(request.setAction(LocalHostService.STOP));
                return;
            }
            if (!"start".equals(action)) return;
            JSONObject config = new JSONObject(rawConfig);
            if (!"Java".equals(config.getString("edition")) || !config.getString("loader").matches("Vanilla|Paper|Fabric"))
                throw new IllegalArgumentException("التشغيل المحلي متاح لـ Java مع Vanilla أو Paper أو Fabric.");
            JSONObject selected = config.optJSONObject("file");
            String uri = null;
            if (selected != null) {
                String name = selected.getString("name");
                long size = selected.getLong("size");
                uri = activity.getSharedPreferences("host-files", Context.MODE_PRIVATE).getString(name + ":" + size, null);
                if (uri == null || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))
                    throw new IllegalArgumentException("أعد اختيار ملف JAR من صفحة الإصدار أو شغّل بدون ملف مخصص.");
            }
            activity.startForegroundService(request.setAction(LocalHostService.START)
                .putExtra("config", rawConfig).putExtra("localJar", uri));
        } catch (Exception ex) {
            Toast.makeText(activity, ex.getMessage() == null ? "تعذّر طلب تشغيل السيرفر." : ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private String localAddress() {
        ConnectivityManager connectivity = activity.getSystemService(ConnectivityManager.class);
        if (connectivity == null) return "";
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
            LinkProperties properties = connectivity.getLinkProperties(network);
            if (caps == null || properties == null || (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            for (LinkAddress address : properties.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address) return address.getAddress().getHostAddress();
            }
        }
        return "";
    }
}
