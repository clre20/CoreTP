package clre20.coreTP.listener;

import clre20.coreTP.CoreTP;
import clre20.coreTP.Module;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

public final class PlayerListener implements Listener {

    private final CoreTP plugin;
    /**
     * 死亡到重生後一小段時間內，其他插件的傳送不記錄：很多重生點／大廳插件會先讓玩家在原世界出生點重生，
     * 再傳送到別的世界，這時的出發點是出生點，記下來會蓋掉真正的死亡位置。值：到期時間（死亡中為 Long.MAX_VALUE）。
     */
    private final Map<UUID, Long> respawnGuard = new HashMap<>();

    public PlayerListener(CoreTP plugin) {
        this.plugin = plugin;
    }

    /** 登入前在非同步執行緒讀取資料，主執行緒不碰硬碟。 */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        try {
            plugin.data().preLogin(event.getUniqueId(), event.getName());
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, clre20.coreTP.config.ConsoleText.t("player-load-failed", "player", event.getName()), e);
            // 寧可請玩家重新登入，也不要用空白資料蓋掉原本的資料
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    plugin.messages().text("general.data-load-failed"));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.data().join(player);
        // 有 HttpHub 時由 HttpHub 統一在登入 3 秒後提醒（避免重複提醒與重複查詢）
        if (plugin.settings().updateNotifyOnJoin && player.hasPermission("coretp.version")
                && !Bukkit.getPluginManager().isPluginEnabled("HttpHub")) {
            UUID id = player.getUniqueId();
            Bukkit.getScheduler().runTaskLater(plugin, () -> plugin.updates().notifyIfOutdated(id), 60L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        plugin.teleports().quit(id);
        plugin.tpa().quit(id);
        plugin.homeInput().quit(id);
        respawnGuard.remove(id);
        plugin.data().quit(id);
    }

    /** 高頻事件：沒有人在等待傳送時第一行就返回。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (plugin.teleports().idle() || !event.hasChangedBlock()) {
            return;
        }
        plugin.teleports().onMove(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (plugin.teleports().idle() || !(event.getEntity() instanceof Player player)) {
            return;
        }
        plugin.teleports().onDamage(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!plugin.settings().module(Module.BACK).enabled()) {
            return;
        }
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        String result;
        if (plugin.teleports().isSelfTeleporting(id)) {
            // CoreTP 自己發起的傳送一定記錄出發點
            result = plugin.backs().record(player, event.getFrom(), false, true);
        } else if (inRespawnGuard(id)) {
            result = "respawn"; // 重生後的轉送，出發點不是玩家自己去的地方
        } else if (plugin.settings().backCauses.contains(event.getCause())) {
            result = plugin.backs().record(player, event.getFrom(), false, false);
        } else {
            result = "cause";
        }
        if (plugin.settings().backDebug) {
            debug(player, event.getCause().name(), event.getFrom(), event.getTo(), result);
        }
    }

    private boolean inRespawnGuard(UUID id) {
        if (respawnGuard.isEmpty()) {
            return false;
        }
        Long until = respawnGuard.get(id);
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() <= until) {
            return true;
        }
        respawnGuard.remove(id);
        return false;
    }

    /** back.yml debug: true 時，在後台印出每次傳送與死亡的記錄結果。 */
    private void debug(Player player, String cause, org.bukkit.Location from, @org.jetbrains.annotations.Nullable org.bukkit.Location to,
                       String result) {
        plugin.getLogger().info(clre20.coreTP.config.ConsoleText.t("back-debug", "player", player.getName(),
                "cause", cause, "from", describe(from), "to", to == null ? "-" : describe(to),
                "result", clre20.coreTP.config.ConsoleText.t("back-debug-result." + result)));
    }

    private static String describe(org.bukkit.Location l) {
        return (l.getWorld() == null ? "?" : l.getWorld().getName()) + " "
                + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!plugin.settings().module(Module.BACK).enabled()) {
            return;
        }
        if (plugin.settings().backRespawnIgnoreMs > 0) {
            respawnGuard.put(event.getEntity().getUniqueId(), Long.MAX_VALUE);
        }
        String result = plugin.settings().backRecordDeath
                ? plugin.backs().record(event.getEntity(), event.getEntity().getLocation(), true, true)
                : "death-off";
        if (plugin.settings().backDebug) {
            debug(event.getEntity(), "DEATH", event.getEntity().getLocation(), null, result);
        }
    }

    /** 重生後再忽略一小段時間，讓重生點插件的轉送不被記錄。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (respawnGuard.containsKey(id)) {
            respawnGuard.put(id, System.currentTimeMillis() + plugin.settings().backRespawnIgnoreMs);
        }
    }
}
