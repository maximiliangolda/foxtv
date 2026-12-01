package app.foxtv.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.text.TextUtils;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Which apps exist, which are favourites (in the user's order) and which are hidden. */
final class Apps {
    /** Pinned on first start when installed, in this order. */
    private static final String[] PREFERRED = {
        "com.netflix.ninja",
        "com.amazon.amazonvideo.livingroom",
        "com.amazon.firebat",
        "com.disney.disneyplus",
        "com.teamsmart.videomanager.tv",
        "com.liskovsoft.smarttubetv.beta",
        "com.amazon.firetv.youtube",
        "com.plexapp.android",
        "org.jellyfin.androidtv",
        "org.xbmc.kodi",
        "com.spotify.tv.android",
    };
    private static final int FIRST_FAVORITES = 6;
    /** Never listed: our own entry, Amazon's home screen and the background AirPlay receiver. */
    private static final List<String> EXCLUDE = Arrays.asList("com.amazon.tv.launcher",
            // the AirPlay receiver runs in the background and is reached through "Streamen"
            "io.github.jqssun.airplay");

    final SharedPreferences prefs;
    private final Context context;
    private final Map<String, App> cache = new HashMap<>();
    final List<App> favorites = new ArrayList<>();
    final List<App> others = new ArrayList<>();
    final List<App> hidden = new ArrayList<>();
    /** Recently opened apps that are not favourites, newest first. Kept only on this device. */
    final List<App> recents = new ArrayList<>();
    /** User folders in their order, each with its apps (A–Z). Apps in a folder leave "Alle Apps". */
    final Map<String, List<App>> folders = new LinkedHashMap<>();
    private static final int RECENTS = 10;

    Apps(Context c) {
        context = c;
        prefs = c.getSharedPreferences("foxtv", Context.MODE_PRIVATE);
    }

    void reload() {
        PackageManager pm = context.getPackageManager();
        Map<String, App> found = new LinkedHashMap<>();
        collect(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, true, found);
        collect(pm, Intent.CATEGORY_LAUNCHER, false, found);

        if (!prefs.getBoolean("init", false)) {
            List<String> first = new ArrayList<>();
            for (String p : PREFERRED) if (found.containsKey(p) && first.size() < FIRST_FAVORITES) first.add(p);
            for (App a : sorted(found.values())) {
                if (first.size() >= FIRST_FAVORITES) break;
                if (a.leanback && !first.contains(a.pkg) && !a.pkg.startsWith("com.amazon.")) first.add(a.pkg);
            }
            prefs.edit().putBoolean("init", true).putString("fav", TextUtils.join(",", first)).apply();
        }

        List<String> fav = list("fav"), hide = list("hidden");
        favorites.clear();
        others.clear();
        hidden.clear();
        for (String p : fav) {
            App a = found.get(p);
            if (a != null && !hide.contains(p)) favorites.add(a);
        }
        folders.clear();
        for (String f : folderNames()) folders.put(f, new ArrayList<>());
        for (App a : sorted(found.values())) {
            String folder = folderOf(a);
            if (hide.contains(a.pkg)) hidden.add(a);
            else if (folder != null && folders.containsKey(folder)) folders.get(folder).add(a);
            else if (!fav.contains(a.pkg)) others.add(a);
        }
        recents.clear();
        for (String p : list("recent")) {
            App a = found.get(p);
            if (a != null && !fav.contains(p) && !hide.contains(p) && recents.size() < RECENTS) recents.add(a);
        }
        cache.keySet().retainAll(found.keySet());
    }

    // ---------------------------------------------------------------- folders

    List<String> folderNames() {
        List<String> out = new ArrayList<>();
        for (String f : prefs.getString("folders", "").split("\\|")) if (!f.isEmpty()) out.add(f);
        return out;
    }

    private void saveFolders(List<String> names) {
        prefs.edit().putString("folders", TextUtils.join("|", names)).apply();
    }

    String folderOf(App a) {
        return prefs.getString("folder." + a.pkg, null);
    }

    /** Puts an app into a folder (created if new), or out of any with null. */
    void setFolder(App a, String name) {
        if (name == null) {
            prefs.edit().remove("folder." + a.pkg).apply();
            return;
        }
        name = clean(name);
        List<String> names = folderNames();
        if (!names.contains(name)) {
            names.add(name);
            saveFolders(names);
        }
        prefs.edit().putString("folder." + a.pkg, name).apply();
    }

    void renameFolder(String from, String to) {
        to = clean(to);
        List<String> names = folderNames();
        int i = names.indexOf(from);
        if (i < 0 || to.isEmpty() || names.contains(to)) return;
        names.set(i, to);
        saveFolders(names);
        SharedPreferences.Editor e = prefs.edit();
        for (Map.Entry<String, ?> en : prefs.getAll().entrySet()) {
            if (en.getKey().startsWith("folder.") && from.equals(en.getValue())) e.putString(en.getKey(), to);
        }
        e.apply();
    }

    /** Deletes a folder; its apps go back to "Alle Apps". */
    void deleteFolder(String name) {
        List<String> names = folderNames();
        names.remove(name);
        saveFolders(names);
        SharedPreferences.Editor e = prefs.edit();
        for (Map.Entry<String, ?> en : prefs.getAll().entrySet()) {
            if (en.getKey().startsWith("folder.") && name.equals(en.getValue())) e.remove(en.getKey());
        }
        e.apply();
    }

    void moveFolder(String name, int d) {
        List<String> names = folderNames();
        int i = names.indexOf(name), j = i + d;
        if (i < 0 || j < 0 || j >= names.size()) return;
        Collections.swap(names, i, j);
        saveFolders(names);
    }

    private static String clean(String s) {
        return s.replace("|", " ").trim();
    }

    /** Remembers that an app was opened: first in "recent", and its time. */
    void used(App a) {
        List<String> r = list("recent");
        r.remove(a.pkg);
        r.add(0, a.pkg);
        while (r.size() > 30) r.remove(r.size() - 1);
        prefs.edit().putString("recent", TextUtils.join(",", r))
                .putLong("used." + a.pkg, System.currentTimeMillis()).apply();
    }

    long lastUsed(App a) {
        return prefs.getLong("used." + a.pkg, 0);
    }

    private void collect(PackageManager pm, String category, boolean leanback, Map<String, App> out) {
        List<ResolveInfo> list = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(category), 0);
        for (ResolveInfo ri : list) {
            String p = ri.activityInfo.packageName;
            if (p.equals(context.getPackageName()) || EXCLUDE.contains(p) || out.containsKey(p)) continue;
            App a = cache.get(p);
            if (a == null) {
                a = new App(p);
                cache.put(p, a);
            }
            CharSequence label = ri.loadLabel(pm);
            a.label = label == null ? p : label.toString().trim();
            a.component = new android.content.ComponentName(p, ri.activityInfo.name);
            a.info = ri.activityInfo;
            a.leanback = leanback;
            out.put(p, a);
        }
    }

    private static List<App> sorted(Iterable<App> in) {
        List<App> out = new ArrayList<>();
        for (App a : in) out.add(a);
        final Collator col = Collator.getInstance();
        col.setStrength(Collator.PRIMARY);
        Collections.sort(out, (x, y) -> col.compare(x.label, y.label));
        return out;
    }

    boolean isFavorite(App a) {
        return list("fav").contains(a.pkg);
    }

    void toggleFavorite(App a) {
        List<String> fav = list("fav");
        if (!fav.remove(a.pkg)) fav.add(a.pkg);
        save("fav", fav);
    }

    void hide(App a, boolean hide) {
        List<String> h = list("hidden");
        h.remove(a.pkg);
        if (hide) h.add(a.pkg);
        save("hidden", h);
    }

    /** Moves a favourite by one place. Returns false at either end. */
    boolean move(App a, int delta) {
        List<String> fav = new ArrayList<>();
        for (App f : favorites) fav.add(f.pkg);
        int i = fav.indexOf(a.pkg), j = i + delta;
        if (i < 0 || j < 0 || j >= fav.size()) return false;
        Collections.swap(fav, i, j);
        // Favourites that are uninstalled or hidden keep their place at the end.
        for (String p : list("fav")) if (!fav.contains(p)) fav.add(p);
        save("fav", fav);
        return true;
    }

    private List<String> list(String key) {
        String s = prefs.getString(key, "");
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    private void save(String key, List<String> v) {
        prefs.edit().putString(key, TextUtils.join(",", v)).apply();
    }
}
