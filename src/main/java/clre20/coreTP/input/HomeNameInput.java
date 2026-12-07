package clre20.coreTP.input;

import clre20.coreTP.CoreTP;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Java 版從選單設定家：點按鈕後，下一則聊天訊息當作家的名稱（不會發到聊天室）。
 * 只存 UUID 與到期時間；聊天事件在非同步執行緒，所以用 ConcurrentHashMap，實際設定排回主執行緒。
 */
public final class HomeNameInput implements Listener {

    private final CoreTP plugin;
    private final Map<UUID, Long> waiting = new ConcurrentHashMap<>();

    public HomeNameInput(CoreTP plugin) {
        this.plugin = plugin;
    }

    /** 開始等待玩家在聊天室輸入名稱（已經在等待時重新計時）。 */
    public void begin(Player p) {
        int seconds = plugin.settings().homeInputSeconds;
        waiting.put(p.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
        plugin.messages().send(p, "home.input-prompt", "max", plugin.settings().homeNameLength, "seconds", seconds);
    }

    public void quit(UUID id) {
        waiting.remove(id);
    }

    public void clear() {
        waiting.clear();
    }

    /** 最先處理，取消後其他聊天插件（含轉發到 Discord 的）都不會收到。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        if (waiting.isEmpty()) {
            return;
        }
        UUID id = event.getPlayer().getUniqueId();
        Long until = waiting.remove(id);
        if (until == null || System.currentTimeMillis() > until) {
            return; // 沒在等待或已過期：照常聊天
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).strip();
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(id);
            if (p == null) {
                return;
            }
            for (String word : plugin.messages().rawList("home.input-cancel-words")) {
                if (word.equalsIgnoreCase(text)) {
                    plugin.messages().send(p, "home.input-cancelled");
                    return;
                }
            }
            // 名稱驗證、權限、世界、數量上限都在 set 裡檢查
            plugin.homes().set(p, text);
        });
    }
}
