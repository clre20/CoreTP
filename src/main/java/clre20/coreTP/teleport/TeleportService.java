package clre20.coreTP.teleport;

import clre20.coreTP.CoreTP;
import clre20.coreTP.Module;
import clre20.coreTP.config.ModuleSettings;
import clre20.coreTP.economy.Economy;
import clre20.coreTP.economy.VaultEconomy;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 所有傳送共用的流程：世界停用檢查 → 冷卻 → 費用 → 落點安全確認 → 等待倒數 → 取得目的地 → 安全檢查 → 扣款 → 傳送。
 * 落點不安全時先跳出確認介面，玩家按「仍要前往」才開始倒數。
 * 只存 UUID，不長期持有 Player。全部在主執行緒執行。
 */
public final class TeleportService {

    /** 取得目的地的結果；loc 為 null 時以 failKey 的訊息告知玩家。 */
    public record Resolved(@Nullable Location loc, @Nullable String failKey) {
        public static Resolved ok(Location loc) {
            return new Resolved(loc, null);
        }

        public static Resolved fail(String key) {
            return new Resolved(null, key);
        }
    }

    public interface Destination {
        /** 事前檢查用的目的地；還不知道時回傳 null（例如隨機傳送）。 */
        @Nullable Location peek();

        /** 等待結束後才呼叫，取得實際要傳送的位置。 */
        CompletableFuture<Resolved> resolve();

        static Destination fixed(Location loc) {
            return new Destination() {
                @Override
                public Location peek() {
                    return loc;
                }

                @Override
                public CompletableFuture<Resolved> resolve() {
                    return CompletableFuture.completedFuture(Resolved.ok(loc));
                }
            };
        }
    }

    private static final class Warmup {
        Module module;
        UUID payer;
        Destination dest;
        Runnable onDone;
        int remaining;
        /** 玩家已確認過的不安全落點（null = 還沒確認）。 */
        @Nullable Location accepted;
        UUID world;
        int bx, by, bz;
        BukkitTask task;
    }

    /** 等待玩家確認的不安全傳送。只存 UUID 與目的地，不持有 Player。 */
    private record Pending(long token, Module module, UUID payer, Destination dest, @Nullable Runnable onDone,
                           Location at, long expiresAt) {
    }

    private static final int MODULES = Module.values().length;

    private final CoreTP plugin;
    private final Map<UUID, Warmup> warmups = new HashMap<>();
    private final Set<UUID> busy = new HashSet<>();
    private final Set<UUID> selfTeleporting = new HashSet<>();
    private final Map<UUID, long[]> cooldowns = new HashMap<>();
    private final Map<UUID, Pending> pendings = new HashMap<>();
    private long nextToken;
    private final boolean vaultPresent;
    private Economy economy;

    public TeleportService(CoreTP plugin) {
        this.plugin = plugin;
        this.vaultPresent = Bukkit.getPluginManager().getPlugin("Vault") != null;
    }

    private @Nullable Economy economy() {
        if (!vaultPresent) {
            return null;
        }
        if (economy == null) {
            economy = VaultEconomy.find();
        }
        return economy;
    }

    // ---------------------------------------------------------------- 對外

    /** 沒有任何人在等待傳送時，高頻事件可以直接略過。 */
    public boolean idle() {
        return warmups.isEmpty();
    }

    /** 這次傳送是否由本插件發起（返回功能用來判斷要不要強制記錄）。 */
    public boolean isSelfTeleporting(UUID uuid) {
        return !selfTeleporting.isEmpty() && selfTeleporting.contains(uuid);
    }

    public boolean isTeleporting(UUID uuid) {
        return warmups.containsKey(uuid) || busy.contains(uuid);
    }

    /** 發送請求前的檢查（世界、冷卻），不通過時已經告知玩家。 */
    public boolean precheck(Player mover, Player payer, Module module, @Nullable Location peek) {
        ModuleSettings s = plugin.settings().module(module);
        return checkWorlds(mover, payer, s, peek) && checkCooldown(mover, payer, module);
    }

    /**
     * 開始一次傳送。
     *
     * @param mover 實際被傳送的玩家
     * @param payer 付費與計算冷卻的玩家（通常與 mover 相同）
     * @return 是否通過事前檢查並開始（不代表傳送一定成功）
     */
    public boolean start(Player mover, Player payer, Module module, Destination dest, @Nullable Runnable onDone) {
        return start(mover, payer, module, dest, onDone, null);
    }

    private boolean start(Player mover, Player payer, Module module, Destination dest, @Nullable Runnable onDone,
                          @Nullable Location accepted) {
        UUID id = mover.getUniqueId();
        if (isTeleporting(id)) {
            plugin.messages().send(mover, "teleport.already");
            return false;
        }
        ModuleSettings s = plugin.settings().module(module);
        if (!s.enabled()) {
            notify(mover, payer, "general.module-disabled");
            return false;
        }
        Location peek = dest.peek();
        if (!checkWorlds(mover, payer, s, peek) || !checkCooldown(mover, payer, module)) {
            return false;
        }
        if (peek != null && !canAfford(mover, payer, cost(s, payer, mover.getLocation(), peek))) {
            return false;
        }
        // 新的傳送取代還沒回覆的確認
        pendings.remove(id);

        // 倒數前先檢查落點：不安全就先問玩家，確認後才開始倒數
        if (accepted == null && peek != null && peek.getWorld() != null && safetyApplies(module)) {
            busy.add(id);
            UUID payerId = payer.getUniqueId();
            Location at = peek.clone();
            CompletableFuture<?> chunk;
            try {
                chunk = at.getWorld().getChunkAtAsync(at);
            } catch (RuntimeException e) {
                chunk = CompletableFuture.failedFuture(e);
            }
            chunk.whenComplete((c, err) -> sync(() -> guarded(id, () -> {
                busy.remove(id);
                Player m = Bukkit.getPlayer(id);
                if (m == null) {
                    return;
                }
                Player pay = payerId.equals(id) ? m : Bukkit.getPlayer(payerId);
                if (pay == null) {
                    plugin.messages().send(m, "teleport.payer-offline");
                    return;
                }
                if (err != null) {
                    notify(m, pay, "teleport.failed");
                    return;
                }
                if (!Safety.isSafeDestination(at)) {
                    askConfirm(m, pay, module, dest, onDone, at);
                    return;
                }
                beginWarmup(m, pay, module, dest, onDone, null);
            })));
            return true;
        }
        beginWarmup(mover, payer, module, dest, onDone, accepted);
        return true;
    }

    private void beginWarmup(Player mover, Player payer, Module module, Destination dest, @Nullable Runnable onDone,
                             @Nullable Location accepted) {
        UUID id = mover.getUniqueId();
        ModuleSettings s = plugin.settings().module(module);
        int seconds = mover.hasPermission("coretp.bypass.warmup") ? 0 : s.warmupSeconds();
        if (seconds <= 0) {
            execute(mover, payer.getUniqueId(), module, dest, onDone, accepted);
            return;
        }

        Warmup w = new Warmup();
        w.module = module;
        w.payer = payer.getUniqueId();
        w.dest = dest;
        w.onDone = onDone;
        w.remaining = seconds;
        w.accepted = accepted;
        Location at = mover.getLocation();
        w.world = mover.getWorld().getUID();
        w.bx = at.getBlockX();
        w.by = at.getBlockY();
        w.bz = at.getBlockZ();
        warmups.put(id, w);
        plugin.messages().send(mover, "teleport.warmup-start", "seconds", seconds);
        showCountdown(mover, seconds);
        w.task = Bukkit.getScheduler().runTaskTimer(plugin, () -> tick(id), 20L, 20L);
    }

    /** 確認介面按下「仍要前往」。token 用來確認按的是目前這一次的介面，不是舊的。 */
    public void confirmUnsafe(Player mover, long token) {
        UUID id = mover.getUniqueId();
        Pending pd = pendings.get(id);
        if (pd == null || pd.token() != token) {
            plugin.messages().send(mover, "teleport.confirm-expired");
            return;
        }
        pendings.remove(id);
        if (System.currentTimeMillis() > pd.expiresAt()) {
            plugin.messages().send(mover, "teleport.confirm-expired");
            return;
        }
        Player payer = pd.payer().equals(id) ? mover : Bukkit.getPlayer(pd.payer());
        if (payer == null) {
            plugin.messages().send(mover, "teleport.payer-offline");
            return;
        }
        // 重新走一次完整的檢查（世界、冷卻、費用），只略過已確認過的落點檢查
        start(mover, payer, pd.module(), pd.dest(), pd.onDone(), pd.at());
    }

    /** 確認介面按下「取消」。 */
    public void declineUnsafe(Player mover, long token) {
        UUID id = mover.getUniqueId();
        Pending pd = pendings.get(id);
        if (pd == null || pd.token() != token) {
            return;
        }
        pendings.remove(id);
        Player payer = pd.payer().equals(id) ? mover : Bukkit.getPlayer(pd.payer());
        if (payer != null) {
            notify(mover, payer, "teleport.cancelled");
        } else {
            plugin.messages().send(mover, "teleport.cancelled");
        }
    }

    /** PlayerMoveEvent：呼叫前已確認 idle() 為 false 且換了方塊。 */
    public void onMove(Player player) {
        Warmup w = warmups.get(player.getUniqueId());
        if (w != null && plugin.settings().module(w.module).cancelOnMove()) {
            cancel(player.getUniqueId(), "teleport.cancelled-move");
        }
    }

    public void onDamage(Player player) {
        Warmup w = warmups.get(player.getUniqueId());
        if (w != null && plugin.settings().module(w.module).cancelOnDamage()) {
            cancel(player.getUniqueId(), "teleport.cancelled-damage");
        }
    }

    public void cancel(UUID id, @Nullable String messageKey) {
        Warmup w = warmups.remove(id);
        if (w == null) {
            return;
        }
        if (w.task != null) {
            w.task.cancel();
        }
        if (messageKey != null) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                plugin.messages().send(p, messageKey);
            }
        }
    }

    public void quit(UUID id) {
        cancel(id, null);
        pendings.remove(id);
        busy.remove(id);
        selfTeleporting.remove(id);
        long[] cd = cooldowns.get(id);
        if (cd != null && expired(cd, System.currentTimeMillis())) {
            cooldowns.remove(id);
        }
    }

    /** 清掉已經過期的冷卻紀錄，避免離線玩家的資料一直留在記憶體。 */
    public void pruneCooldowns() {
        if (!pendings.isEmpty()) {
            long now = System.currentTimeMillis();
            pendings.values().removeIf(pd -> now > pd.expiresAt());
        }
        if (cooldowns.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        cooldowns.values().removeIf(cd -> expired(cd, now));
    }

    public void setCooldown(UUID id, Module module, int seconds) {
        if (seconds <= 0) {
            return;
        }
        long until = System.currentTimeMillis() + seconds * 1000L;
        long[] cd = cooldowns.computeIfAbsent(id, k -> new long[MODULES]);
        if (until > cd[module.ordinal()]) {
            cd[module.ordinal()] = until;
        }
    }

    public void shutdown() {
        for (Warmup w : warmups.values()) {
            if (w.task != null) {
                w.task.cancel();
            }
        }
        warmups.clear();
        pendings.clear();
        busy.clear();
        selfTeleporting.clear();
        cooldowns.clear();
    }

    /** 重載設定時取消所有等待中的傳送。 */
    public void cancelAll() {
        pendings.clear();
        for (UUID id : new HashSet<>(warmups.keySet())) {
            cancel(id, "teleport.cancelled");
        }
    }

    // ---------------------------------------------------------------- 流程

    private void tick(UUID id) {
        Warmup w = warmups.get(id);
        if (w == null) {
            return;
        }
        Player p = Bukkit.getPlayer(id);
        if (p == null) {
            cancel(id, null);
            return;
        }
        // 等待期間被其他方式移走（傳送、換世界）也算移動
        if (plugin.settings().module(w.module).cancelOnMove()) {
            Location at = p.getLocation();
            if (!p.getWorld().getUID().equals(w.world) || Math.abs(at.getBlockX() - w.bx) > 1
                    || Math.abs(at.getBlockY() - w.by) > 1 || Math.abs(at.getBlockZ() - w.bz) > 1) {
                cancel(id, "teleport.cancelled-move");
                return;
            }
        }
        if (--w.remaining > 0) {
            showCountdown(p, w.remaining);
            return;
        }
        warmups.remove(id);
        w.task.cancel();
        execute(p, w.payer, w.module, w.dest, w.onDone, w.accepted);
    }

    private void showCountdown(Player p, int seconds) {
        if (plugin.settings().countdownActionbar) {
            p.sendActionBar(plugin.messages().text("teleport.countdown", "seconds", seconds));
        } else {
            plugin.messages().send(p, "teleport.countdown", "seconds", seconds);
        }
    }

    private void execute(Player mover, UUID payerId, Module module, Destination dest, @Nullable Runnable onDone,
                         @Nullable Location accepted) {
        UUID id = mover.getUniqueId();
        busy.add(id);
        CompletableFuture<Resolved> future;
        try {
            future = dest.resolve();
        } catch (RuntimeException e) {
            busy.remove(id);
            plugin.messages().send(mover, "teleport.failed");
            return;
        }
        future.whenComplete((res, err) -> sync(() -> guarded(id, () -> afterResolve(id, payerId, module, dest, res, err, onDone, accepted))));
    }

    /** 流程中任何例外（例如經濟插件出錯）都要解除「傳送中」狀態，不能讓玩家卡住。 */
    private void guarded(UUID id, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            busy.remove(id);
            selfTeleporting.remove(id);
            plugin.getLogger().log(java.util.logging.Level.WARNING, clre20.coreTP.config.ConsoleText.t("teleport-error"), e);
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                plugin.messages().send(p, "teleport.failed");
            }
        }
    }

    private void afterResolve(UUID id, UUID payerId, Module module, Destination dest, @Nullable Resolved res, @Nullable Throwable err,
                              @Nullable Runnable onDone, @Nullable Location accepted) {
        Player mover = Bukkit.getPlayer(id);
        if (mover == null) {
            busy.remove(id);
            return;
        }
        Player payer = payerId.equals(id) ? mover : Bukkit.getPlayer(payerId);
        if (payer == null) {
            busy.remove(id);
            plugin.messages().send(mover, "teleport.payer-offline");
            return;
        }
        if (err != null || res == null || res.loc() == null || res.loc().getWorld() == null) {
            busy.remove(id);
            notify(mover, payer, res != null && res.failKey() != null ? res.failKey() : "teleport.failed");
            return;
        }
        Location loc = res.loc();
        ModuleSettings s = plugin.settings().module(module);
        // 等待期間玩家可能換了世界，設定也可能被重載，再檢查一次
        if (!s.enabled() || !checkWorlds(mover, payer, s, loc)) {
            busy.remove(id);
            return;
        }
        // 倒數期間落點可能變了（方塊被改、TPA 對方移動），再檢查一次
        if (!safetyApplies(module)) {
            finish(mover, payer, module, s, loc, onDone);
            return;
        }
        loc.getWorld().getChunkAtAsync(loc).whenComplete((chunk, chunkErr) -> sync(() -> {
            Player m = Bukkit.getPlayer(id);
            Player pay = payerId.equals(id) ? m : Bukkit.getPlayer(payerId);
            if (m == null || pay == null) {
                busy.remove(id);
                return;
            }
            guarded(id, () -> {
                if (chunkErr != null) {
                    busy.remove(id);
                    notify(m, pay, "teleport.failed");
                    return;
                }
                // 已確認過的落點（同一個位置附近）直接放行；TPA 對方換了位置就要重新確認
                if (!sameSpot(accepted, loc) && !Safety.isSafeDestination(loc)) {
                    busy.remove(id);
                    askConfirm(m, pay, module, dest, onDone, loc);
                    return;
                }
                finish(m, pay, module, s, loc, onDone);
            });
        }));
    }

    private void finish(Player mover, Player payer, Module module, ModuleSettings s, Location loc,
                        @Nullable Runnable onDone) {
        UUID id = mover.getUniqueId();
        UUID payerId = payer.getUniqueId();
        double cost = cost(s, payer, mover.getLocation(), loc);
        Economy econ = economy();
        if (cost > 0 && econ != null) {
            if (!canAfford(mover, payer, cost)) {
                busy.remove(id);
                return;
            }
            if (!econ.withdraw(payer, cost)) {
                busy.remove(id);
                notify(mover, payer, "teleport.failed");
                return;
            }
        } else {
            cost = 0;
        }
        double charged = cost;
        boolean skipCooldown = payer.hasPermission("coretp.bypass.cooldown");

        selfTeleporting.add(id);
        CompletableFuture<Boolean> teleport;
        try {
            teleport = mover.teleportAsync(loc, TeleportCause.PLUGIN);
        } catch (RuntimeException e) {
            teleport = CompletableFuture.failedFuture(e);
        }
        teleport.whenComplete((ok, err) -> sync(() -> {
            selfTeleporting.remove(id);
            busy.remove(id);
            Player m = Bukkit.getPlayer(id);
            Player pay = Bukkit.getPlayer(payerId);
            if (err == null && Boolean.TRUE.equals(ok)) {
                if (!skipCooldown) {
                    setCooldown(payerId, module, s.cooldownSeconds());
                }
                if (m != null) {
                    plugin.messages().send(m, "teleport.success");
                }
                if (charged > 0 && pay != null && econ != null) {
                    plugin.messages().send(pay, "teleport.charged", "cost", econ.format(charged));
                }
                if (onDone != null) {
                    onDone.run();
                }
            } else {
                // 傳送沒有成功：退款
                if (charged > 0 && econ != null) {
                    if (!econ.deposit(Bukkit.getOfflinePlayer(payerId), charged)) {
                        // 退款被經濟插件拒絕：記在後台，方便手動補回
                        plugin.getLogger().warning(clre20.coreTP.config.ConsoleText.t("refund-failed", "uuid", payerId,
                                "amount", econ.format(charged)));
                    }
                }
                if (m != null) {
                    plugin.messages().send(m, "teleport.failed");
                }
            }
        }));
    }

    // ---------------------------------------------------------------- 落點確認

    /** 隨機傳送自己只會挑安全的位置，不需要確認；其餘功能都要檢查。 */
    private boolean safetyApplies(Module module) {
        return plugin.settings().safetyCheck && module != Module.RTP;
    }

    /** 實際落點是否還在玩家確認過的位置（同世界、每軸 1 格內）。 */
    private static boolean sameSpot(@Nullable Location accepted, Location loc) {
        return accepted != null && accepted.getWorld() != null && accepted.getWorld().equals(loc.getWorld())
                && Math.abs(accepted.getBlockX() - loc.getBlockX()) <= 1
                && Math.abs(accepted.getBlockY() - loc.getBlockY()) <= 1
                && Math.abs(accepted.getBlockZ() - loc.getBlockZ()) <= 1;
    }

    /** 落點不安全：設定關閉確認時直接取消，否則記下這次傳送並開啟確認介面。 */
    private void askConfirm(Player mover, Player payer, Module module, Destination dest, @Nullable Runnable onDone,
                            Location at) {
        if (!plugin.settings().safetyConfirm || at.getWorld() == null) {
            notify(mover, payer, "teleport.unsafe");
            return;
        }
        UUID id = mover.getUniqueId();
        long token = ++nextToken;
        int timeout = plugin.settings().safetyConfirmSeconds;
        Location snapshot = at.clone();
        pendings.put(id, new Pending(token, module, payer.getUniqueId(), dest, onDone, snapshot,
                System.currentTimeMillis() + timeout * 1000L));
        plugin.messages().send(mover, "teleport.unsafe-confirm", "seconds", timeout);
        if (!payer.getUniqueId().equals(id)) {
            plugin.messages().send(payer, "teleport.unsafe-waiting", "player", mover.getName());
        }
        String world = snapshot.getWorld().getName();
        int x = snapshot.getBlockX(), y = snapshot.getBlockY(), z = snapshot.getBlockZ();
        // 下一個 tick 才開介面：可能是從箱子介面的點擊事件裡觸發的
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(id);
            Pending cur = pendings.get(id);
            if (p != null && cur != null && cur.token() == token) {
                plugin.menus().openUnsafeConfirm(p, token, world, x, y, z, timeout);
            }
        });
    }

    // ---------------------------------------------------------------- 檢查

    private boolean checkWorlds(Player mover, Player payer, ModuleSettings s, @Nullable Location dest) {
        if (s.worldDisabled(mover.getWorld().getName())) {
            notify(mover, payer, "teleport.world-disabled-from");
            return false;
        }
        if (dest != null && dest.getWorld() != null && s.worldDisabled(dest.getWorld().getName())) {
            notify(mover, payer, "teleport.world-disabled-to");
            return false;
        }
        return true;
    }

    private boolean checkCooldown(Player mover, Player payer, Module module) {
        if (payer.hasPermission("coretp.bypass.cooldown")) {
            return true;
        }
        long[] cd = cooldowns.get(payer.getUniqueId());
        if (cd == null) {
            return true;
        }
        long left = cd[module.ordinal()] - System.currentTimeMillis();
        if (left <= 0) {
            return true;
        }
        notify(mover, payer, "teleport.cooldown", "seconds", (left + 999) / 1000);
        return false;
    }

    private boolean canAfford(Player mover, Player payer, double cost) {
        Economy econ = economy();
        if (cost <= 0 || econ == null || econ.has(payer, cost)) {
            return true;
        }
        notify(mover, payer, "teleport.not-enough-money",
                "cost", econ.format(cost), "balance", econ.format(econ.balance(payer)));
        return false;
    }

    private double cost(ModuleSettings s, Player payer, Location from, Location to) {
        if (economy() == null || payer.hasPermission("coretp.bypass.cost")) {
            return 0;
        }
        double cost;
        if (from.getWorld() != null && from.getWorld().equals(to.getWorld())) {
            if (!s.distanceEnabled()) {
                return 0;
            }
            cost = s.distanceBase() + s.distancePerBlock() * from.distance(to);
            cost = Math.max(s.distanceMin(), Math.min(s.distanceMax(), cost));
        } else {
            if (!s.crossWorldEnabled()) {
                return 0;
            }
            cost = s.crossWorldPrice();
        }
        if (!Double.isFinite(cost) || cost <= 0) {
            return 0;
        }
        return Math.round(cost * 100.0) / 100.0;
    }

    private void notify(Player mover, Player payer, String key, Object... vars) {
        plugin.messages().send(mover, key, vars);
        if (!payer.getUniqueId().equals(mover.getUniqueId())) {
            plugin.messages().send(payer, key, vars);
        }
    }

    private void sync(Runnable r) {
        if (Bukkit.isPrimaryThread()) {
            r.run();
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, r);
        }
    }

    private static boolean expired(long[] cd, long now) {
        for (long until : cd) {
            if (until > now) {
                return false;
            }
        }
        return true;
    }
}
