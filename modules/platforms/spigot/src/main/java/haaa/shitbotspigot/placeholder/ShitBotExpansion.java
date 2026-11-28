package haaa.shitbotspigot.placeholder;

import haaa.shitbot.api.PlayerBinding;
import haaa.shitbot.api.ShitBotApi;
import haaa.shitbot.core.runtime.ShitBotRuntime;
import haaa.shitbotspigot.ShitBotSpigot;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;

/** Optional PAPI expansion. SQL runs asynchronously; PAPI callbacks only read bounded snapshots. */
public final class ShitBotExpansion extends PlaceholderExpansion implements AutoCloseable {
    private final ShitBotSpigot plugin;
    private final Map<String, Entry> entries = new LinkedHashMap<String, Entry>(64, 0.75F, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, ShitBotExpansion.Entry> eldest) {
            return size() > 512;
        }
    };
    private volatile boolean closed;

    public ShitBotExpansion(ShitBotSpigot plugin) { this.plugin = plugin; }

    @Override public String getIdentifier() { return "shitbot"; }
    @Override public String getAuthor() { return String.join(", ", plugin.getDescription().getAuthors()); }
    @Override public String getVersion() { return plugin.getDescription().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override public String onRequest(OfflinePlayer player, String params) {
        String key = params.toLowerCase(Locale.ROOT);
        if ("version".equals(key)) return getVersion();
        ShitBotRuntime runtime = plugin.getRuntime();
        if ("ready".equals(key)) return String.valueOf(!closed && runtime != null && runtime.isReady());
        if ("connected".equals(key)) return String.valueOf(!closed && runtime != null
                && runtime.getBotClient().isConnected());
        if ("onebot_connected".equals(key)) return String.valueOf(!closed && runtime != null
                && runtime.getOneBotClient().isConnected());
        if ("official_connected".equals(key)) return String.valueOf(!closed && runtime != null
                && runtime.isOfficialBotConnected());
        if (!"bound".equals(key) && !"whitelisted".equals(key) && !"qq".equals(key)
                && !"official_id".equals(key) && !"login_allowed".equals(key)) return null;
        if (closed || runtime == null || !runtime.isReady() || player == null) return "";
        String playerName = player.getName();
        if (playerName == null || playerName.isEmpty()) return "";
        ShitBotApi api = runtime.getApi();
        Entry entry;
        synchronized (entries) {
            if (closed) return "";
            long now = System.currentTimeMillis();
            entry = entries.get(playerName);
            if (entry == null || entry.api != api || now >= entry.expiresAt) {
                final Entry loading = new Entry(api, now + 10_000L);
                entries.put(playerName, loading);
                api.getBindings(playerName).whenComplete((bindings, error) -> {
                    if (!closed && api.isReady()) {
                        loading.bindings = error == null ? bindings : null;
                        loading.expiresAt = System.currentTimeMillis() + (error == null ? 5_000L : 2_000L);
                    }
                });
                entry = loading;
            }
        }
        List<PlayerBinding> bindings = entry.bindings;
        if (bindings == null) return ""; // Cache miss/failure is unknown, rather than a negative login decision.
        if ("whitelisted".equals(key)) return String.valueOf(!bindings.isEmpty());
        if ("login_allowed".equals(key)) {
            java.util.List<haaa.shitbot.core.database.BindingRecord> records = new java.util.ArrayList<>();
            for (PlayerBinding binding : bindings) records.add(new haaa.shitbot.core.database.BindingRecord(
                    binding.getPlayerName(), binding.getPlayerUuid().orElse(null), binding.getQqId().orElse(""),
                    binding.getCreatedAt(), binding.getUpdatedAt()));
            return String.valueOf(!runtime.getSettings().getBinding().isEnabled()
                    || runtime.getSettings().getBot().permits(playerName, records));
        }
        for (PlayerBinding binding : bindings) {
            if ("bound".equals(key) && binding.hasQqOwner()) return "true";
            if ("qq".equals(key) && "onebot".equals(binding.getPlatform())) return binding.getQqId().orElse("");
            if ("official_id".equals(key) && "qq-official".equals(binding.getPlatform())) return binding.getQqId().orElse("");
        }
        return "bound".equals(key) ? "false" : "";
    }

    @Override public void close() {
        closed = true;
        unregister();
        synchronized (entries) { entries.clear(); }
    }

    private static final class Entry {
        final ShitBotApi api;
        volatile long expiresAt;
        volatile List<PlayerBinding> bindings;
        Entry(ShitBotApi api, long expiresAt) {
            this.api = api;
            this.expiresAt = expiresAt;
        }
    }
}
