# CoreTP

CoreTP 是 Paper 26.1 以上的整合式傳送插件，把玩家互傳（TPA）、家、地標、返回與隨機傳送放在同一個插件裡。每個功能都有自己的設定檔，可以單獨開關、設定等待時間、冷卻、停用的世界與收費方式。Java 版玩家使用箱子介面，基岩版（Floodgate）玩家使用原生表單。

CoreTP 是 [Cback](https://github.com/clre20/CoreTP/releases/tag/v2.0.1) 的後繼版本，第一次啟動時會自動匯入 Cback 的歷史位置。

> **版本檢查提示**：若伺服器有安裝 [HttpHub](https://github.com/clre20/HttpHub)，本插件自動由 HttpHub 集中處理版本檢查與管理員登入通知，避免各插件自開連線與背景執行緒。

## 功能特性

- **玩家互傳**：
  * `/tpa`、`/tpahere`，請求會自動過期，聊天室有可點擊的 [接受] [拒絕] 按鈕
  * 每位玩家同時只能送出一個請求
  * `/tptoggle` 可以關閉接收請求
- **家**：
  * 可設定多個家，數量上限用權限節點分級（`coretp.home.limit.<數量>`）
  * 玩家可以在選單裡把每個家設為「公開」或「私人」
  * 也能直接在選單「我的家」設定新的家：Java 版在聊天室輸入名稱（不會發到聊天室），基岩版跳出輸入框
  * 公開的家會出現在公開清單，擁有者離線時其他玩家也能前往
- **地標**：由管理員建立，可指定選單圖示；預設只有管理員可以使用
- **返回**：
  * 記錄傳送前的位置與死亡點，每位玩家保留最近 10 筆（可調整）
  * `/back` 回到最近一筆，`/eback` 開啟歷史清單
  * 內建時間間隔與最小距離過濾，避免基岩版延遲或防作弊拉回蓋掉真正的位置
- **隨機傳送**：在玩家目前所在的世界內尋找安全落點，各世界可設定不同範圍
- **安全落點檢查**：傳送到家、地標、歷史位置與 TPA 目的地前，檢查是否會窒息、掉進岩漿或虛空；腳下 3 格內要有實心方塊或水，梯子、鷹架、藤蔓等可攀爬方塊不算懸空，下方有岩漿或火則算不安全
- **不安全落點確認**：落點不安全時（例如浮空的家、地獄上層）不會直接取消，而是先跳出確認介面告知玩家，按「仍要前往」才開始倒數；倒數結束時落點若變了（例如 TPA 對方移動）會再確認一次
- **每個功能獨立設定**（`modules/tpa.yml`、`home.yml`、`warp.yml`、`back.yml`、`rtp.yml`）：
  * 等待秒數、移動或受傷是否取消、冷卻秒數
  * 停用的世界：出發地或目的地任一方在清單內就不傳送
  * 收費：依距離、跨世界固定費用，兩者可分別開關，都關閉就是免費（需要 Vault）；傳送失敗會退款，經濟插件拒絕退款時後台會記錄玩家與金額，方便手動補回
- **雙端介面**：Java 版箱子介面（只接受左鍵），基岩版原生表單
- **效能**：
  * 資料只在記憶體讀寫，定時批次寫入 SQLite（預設）或 MySQL；MySQL 斷線時，寫入失敗後下一次存取會立即重新連線
  * 換資料庫類型時啟動自動搬移舊資料；區塊一律非同步載入
- **設定與訊息**：
  * 所有文字都在 `messages.yml`，使用 `&` 顏色代碼
  * 更新版本後缺少的設定與訊息會自動補上，原有的值不會被改掉

## 指令與權限

主指令為 `/coretp`，別名 `/ctp`。

| 指令 | 說明 | 執行端 | 權限節點 | 預設 |
| :--- | :--- | :--- | :--- | :--- |
| `/coretp` | 開啟主選單 | 玩家 | `coretp.use` | 所有人 |
| `/coretp help` | 顯示說明 | 玩家／後台 | `coretp.use` | 所有人 |
| `/coretp reload` | 重新載入設定與訊息 | 玩家／後台 | `coretp.reload` | OP |
| `/coretp version` | 檢查 GitHub 新版本 | 玩家／後台 | `coretp.version` | OP |
| `/tpa <玩家>` | 請求傳送到對方身邊 | 玩家 | `coretp.tpa` | 所有人 |
| `/tpahere <玩家>` | 請求對方傳送過來 | 玩家 | `coretp.tpahere` | 所有人 |
| `/tpaccept [玩家]`、`/tpdeny [玩家]` | 接受／拒絕請求 | 玩家 | `coretp.tpa.respond` | 所有人 |
| `/tpcancel` | 取消自己送出的請求 | 玩家 | `coretp.tpa` 或 `coretp.tpahere` | 所有人 |
| `/tptoggle` | 開關接收請求 | 玩家 | `coretp.tptoggle` | 所有人 |
| `/home [名稱]`、`/homes` | 回家／開啟家的清單 | 玩家 | `coretp.home` | 所有人 |
| `/homes public` | 開啟公開的家清單 | 玩家 | `coretp.home.visit` | 所有人 |
| `/sethome [名稱]` | 設定家 | 玩家 | `coretp.home.set` | 所有人 |
| `/delhome <名稱>` | 刪除家 | 玩家 | `coretp.home.delete` | 所有人 |
| （選單內切換公開／私人） | 公開或隱藏自己的家 | 玩家 | `coretp.home.public` | 所有人 |
| `/warp <名稱>`、`/warps` | 前往地標／開啟地標清單 | 玩家 | `coretp.warp` | OP |
| `/setwarp <名稱> [圖示]` | 建立地標 | 玩家 | `coretp.warp.set` | OP |
| `/delwarp <名稱>` | 刪除地標 | 玩家／後台 | `coretp.warp.delete` | OP |
| `/back` | 回到上一個位置 | 玩家 | `coretp.back` | 所有人 |
| `/eback` | 開啟位置歷史 | 玩家 | `coretp.back.history` | 所有人 |
| `/rtp` | 隨機傳送 | 玩家 | `coretp.rtp` | 所有人 |

> - `coretp.admin`（預設 OP）包含 `coretp.use`、`coretp.warp`、`coretp.warp.set`、`coretp.warp.delete`、`coretp.reload`、`coretp.version`
> - 家的數量：`coretp.home.limit.<數量>`（例如 `coretp.home.limit.10`），沒有時使用 `home.yml` 的 `default-limit`
> - 略過限制的權限預設沒有人擁有（包含管理員），需要時請另外給予：`coretp.bypass.warmup`（不用等待）、`coretp.bypass.cooldown`（沒有冷卻）、`coretp.bypass.cost`（不收費）、`coretp.bypass.toggle`（可對關閉請求的玩家發送）
> - 有 `coretp.version` 的玩家登入 3 秒後，若有新版本會收到提醒

## 使用範例

### 1. 把地標開放給所有玩家

地標預設只有管理員可以使用。要讓玩家也能傳送，用權限插件給予 `coretp.warp`：

```bash
/setwarp spawn BEACON
/lp group default permission set coretp.warp true
```

### 2. 設定隨機傳送收費並停用地獄

編輯 `plugins/CoreTP/modules/rtp.yml`：

```yaml
disabled-worlds:
  - world_nether
cost:
  distance:
    enabled: true
    base: 10.0
    per-block: 0.01
    min: 10.0
    max: 100.0
```

存檔後執行：

```bash
/ctp reload
```

- 收費需要安裝 Vault 與任何一個經濟插件
- 玩家身在 `world_nether` 時無法使用 `/rtp`

### 3. 從 Cback 升級

1. 關閉伺服器
2. 移除 Cback 的 jar，放入 CoreTP 的 jar（`plugins/Cback/` 資料夾留著）
3. 啟動伺服器

CoreTP 會匯入歷史位置，把整個 `Cback` 資料夾壓縮成 `plugins/CoreTP/Cback-backup-<時間>.zip`，確認備份完成後才刪除原資料夾。

- 如果 Cback 的 jar 還在，CoreTP 會暫停所有功能並提示先移除 Cback
- 舊的自訂訊息不會搬移，請到 `messages.yml` 重新調整

## 設定檔

`config.yml`（全域設定）：

| 項目 | 說明 |
| :--- | :--- |
| `storage.save-interval-seconds` | 資料多久批次寫入一次（玩家離線與關服時一定會存） |
| `storage.database.*` | `sqlite`（預設）或 `mysql`，以及 MySQL 連線與資料表前綴 |
| `safety.check-destination` | 傳送前檢查落點是否安全 |
| `safety.confirm-unsafe` | 落點不安全時跳出確認介面（`false` 則直接取消） |
| `safety.confirm-timeout-seconds` | 確認介面的有效秒數 |
| `countdown.actionbar` | 倒數顯示在快捷欄上方（`true`）或聊天室（`false`） |
| `update-checker.check-on-startup`、`update-checker.notify-on-join` | 版本檢查 |
| `gui.filler`、`gui.icons.*` | 箱子介面的填充物與各按鈕圖示 |

各功能的設定在 `modules/` 資料夾：`tpa.yml`、`home.yml`、`warp.yml`、`back.yml`、`rtp.yml`（開關、等待、冷卻、停用世界、收費等）。

`messages.yml`（所有文字，`{大括號}` 是變數）：

| 區段 | 說明 |
| :--- | :--- |
| `general` | 前綴、沒有權限、功能未開啟、重載完成等共用訊息 |
| `help` | `/coretp help` 顯示的說明 |
| `teleport` | 等待倒數、取消、冷卻、餘額不足、世界停用等傳送流程訊息 |
| `tpa`、`home`、`warp`、`back`、`rtp` | 各功能的訊息 |
| `update` | 更新檢查結果 |
| `gui` | 箱子介面的標題、物品名稱與說明 |
| `form` | 基岩版表單文字 |
| `console` | 後台訊息 |

---

# CoreTP

CoreTP is an all-in-one teleport plugin for Paper 26.1+: player-to-player requests (TPA), homes, warps, back and random teleport. Every feature has its own config file, so each one can be switched on or off and given its own warmup, cooldown, disabled worlds and pricing. Java players get chest menus; Bedrock (Floodgate) players get native forms.

CoreTP is the successor to [Cback](https://github.com/clre20/CoreTP/releases/tag/v2.0.1) and imports Cback's location history on first start.

> **Update Checker**: When [HttpHub](https://github.com/clre20/HttpHub) is installed, update checks and admin join notices are handled centrally by HttpHub, so each plugin doesn't open its own connections and background threads.

## Features

- **TPA**:
  * `/tpa` and `/tpahere` with expiring requests and clickable [Accept] [Deny] chat buttons
  * One outgoing request per player
  * `/tptoggle` stops receiving requests
- **Homes**:
  * Multiple homes, with the limit set by permission (`coretp.home.limit.<number>`)
  * Each home can be switched between public and private from the menu
  * New homes can be set from the "My homes" menu: Java players type the name in chat (it is not broadcast), Bedrock players get an input box
  * Public homes are listed for everyone and work while the owner is offline
- **Warps**: created by admins, with a custom menu icon; admin-only by default
- **Back**:
  * Records the location before a teleport and on death, the last 10 per player (configurable)
  * `/back` returns to the latest entry, `/eback` opens the history
  * Time and distance filters stop Bedrock lag or anti-cheat setbacks from overwriting real locations
- **Random teleport**: finds a safe spot in the player's current world, with per-world ranges
- **Safe destinations**: before teleporting to a home, warp, history entry or TPA target, checks for suffocation, lava and the void; there must be a solid block or water within 3 blocks below, climbable blocks such as ladders, scaffolding and vines don't count as a drop, and lava or fire below counts as unsafe
- **Unsafe destination confirmation**: an unsafe destination (a floating home, the Nether roof) is no longer cancelled outright; a confirmation menu warns the player first, and the countdown only starts after they click "Go anyway". If the spot changes before the countdown ends (e.g. the TPA target moves), the player is asked again
- **Per-feature config** (`modules/tpa.yml`, `home.yml`, `warp.yml`, `back.yml`, `rtp.yml`):
  * Warmup, cancel on move or damage, cooldown
  * Disabled worlds: the teleport is refused if either the origin or the destination is listed
  * Pricing: by distance and a flat cross-world fee, each switchable; both off means free (needs Vault)
- **Two interfaces**: chest menus for Java (left click only), native forms for Bedrock
- **Performance**:
  * Data is read and written in memory and batch-saved to SQLite (default) or MySQL; if the MySQL connection drops, the next access after a failed write reconnects right away
  * Data is migrated automatically when you switch database type; chunks load asynchronously
- **Config & messages**:
  * All text is in `messages.yml`, using `&` colour codes
  * Missing settings and messages are added after an update; existing values are kept

## Commands & Permissions

Main command: `/coretp`, alias `/ctp`.

| Command | Description | Executor | Permission Node | Default |
| :--- | :--- | :--- | :--- | :--- |
| `/coretp` | Open the main menu | Player | `coretp.use` | Everyone |
| `/coretp help` | Show help | Player / Console | `coretp.use` | Everyone |
| `/coretp reload` | Reload config and messages | Player / Console | `coretp.reload` | OP |
| `/coretp version` | Check GitHub for a new version | Player / Console | `coretp.version` | OP |
| `/tpa <player>` | Ask to teleport to a player | Player | `coretp.tpa` | Everyone |
| `/tpahere <player>` | Ask a player to teleport to you | Player | `coretp.tpahere` | Everyone |
| `/tpaccept [player]`, `/tpdeny [player]` | Accept / deny a request | Player | `coretp.tpa.respond` | Everyone |
| `/tpcancel` | Cancel your own request | Player | `coretp.tpa` or `coretp.tpahere` | Everyone |
| `/tptoggle` | Turn receiving requests on or off | Player | `coretp.tptoggle` | Everyone |
| `/home [name]`, `/homes` | Go home / open your homes | Player | `coretp.home` | Everyone |
| `/homes public` | Open the public homes list | Player | `coretp.home.visit` | Everyone |
| `/sethome [name]` | Set a home | Player | `coretp.home.set` | Everyone |
| `/delhome <name>` | Delete a home | Player | `coretp.home.delete` | Everyone |
| (public / private switch in the menu) | Show or hide your home | Player | `coretp.home.public` | Everyone |
| `/warp <name>`, `/warps` | Go to a warp / open the warp list | Player | `coretp.warp` | OP |
| `/setwarp <name> [icon]` | Create a warp | Player | `coretp.warp.set` | OP |
| `/delwarp <name>` | Delete a warp | Player / Console | `coretp.warp.delete` | OP |
| `/back` | Return to your last location | Player | `coretp.back` | Everyone |
| `/eback` | Open your location history | Player | `coretp.back.history` | Everyone |
| `/rtp` | Random teleport | Player | `coretp.rtp` | Everyone |

> - `coretp.admin` (OP by default) includes `coretp.use`, `coretp.warp`, `coretp.warp.set`, `coretp.warp.delete`, `coretp.reload` and `coretp.version`
> - Home limit: `coretp.home.limit.<number>` (for example `coretp.home.limit.10`); without it, `default-limit` in `home.yml` applies
> - Bypass permissions are granted to nobody by default, admins included: `coretp.bypass.warmup` (no warmup), `coretp.bypass.cooldown` (no cooldown), `coretp.bypass.cost` (free), `coretp.bypass.toggle` (send to players who turned requests off)
> - Players with `coretp.version` get a notice 3 seconds after joining when a new version is out

## Usage Examples

### 1. Open warps to every player

Warps are admin-only by default. Grant `coretp.warp` with your permission plugin:

```bash
/setwarp spawn BEACON
/lp group default permission set coretp.warp true
```

### 2. Charge for random teleport and disable it in the Nether

Edit `plugins/CoreTP/modules/rtp.yml`:

```yaml
disabled-worlds:
  - world_nether
cost:
  distance:
    enabled: true
    base: 10.0
    per-block: 0.01
    min: 10.0
    max: 100.0
```

Then run:

```bash
/ctp reload
```

- Pricing needs Vault and an economy plugin
- Players standing in `world_nether` cannot use `/rtp`

### 3. Upgrade from Cback

1. Stop the server
2. Remove the Cback jar and add the CoreTP jar (keep the `plugins/Cback/` folder)
3. Start the server

CoreTP imports the location history, zips the whole `Cback` folder to `plugins/CoreTP/Cback-backup-<time>.zip`, and deletes the original folder only after the backup is verified.

- If the Cback jar is still installed, CoreTP pauses every feature and asks you to remove Cback first
- Old custom messages are not carried over; adjust them in `messages.yml`

## Configuration

`config.yml` (global settings):

| Option | Description |
| :--- | :--- |
| `storage.save-interval-seconds` | How often data is batch-saved (always saved on quit and shutdown) |
| `storage.database.*` | `sqlite` (default) or `mysql`, plus the MySQL connection and table prefix |
| `safety.check-destination` | Check that the destination is safe before teleporting |
| `safety.confirm-unsafe` | Ask for confirmation on unsafe destinations (`false` cancels instead) |
| `safety.confirm-timeout-seconds` | How long the confirmation stays valid |
| `countdown.actionbar` | Show the countdown above the hotbar (`true`) or in chat (`false`) |
| `update-checker.check-on-startup`, `update-checker.notify-on-join` | Update checks |
| `gui.filler`, `gui.icons.*` | Chest menu filler and button icons |

Each feature has its own file in `modules/`: `tpa.yml`, `home.yml`, `warp.yml`, `back.yml`, `rtp.yml` (on/off, warmup, cooldown, disabled worlds, pricing and more).

`messages.yml` (all text; `{braces}` are variables):

| Section | Description |
| :--- | :--- |
| `general` | Prefix, no permission, feature disabled, reload done and other shared messages |
| `help` | The text shown by `/coretp help` |
| `teleport` | Countdown, cancellation, cooldown, not enough money, disabled world |
| `tpa`, `home`, `warp`, `back`, `rtp` | Messages for each feature |
| `update` | Update check results |
| `gui` | Chest menu titles, item names and lore |
| `form` | Bedrock form text |
| `console` | Console messages |
