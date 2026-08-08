package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarRules;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.IllegalPluginAccessException;

/**
 * 戦時の保護解除と、終戦後の CoreProtect による建築復元（確定版 2026-08-08 §1-6 / §5-1,2）。
 *
 * <h2>三層構造</h2>
 * <ol>
 *   <li><b>保護解除</b> — ルールで {@code protectionOff} を選んだ戦争の当事国領土だけ、
 *       敵側参戦国の国民に対して {@code ProtectionListener} のキャンセルを通さない。
 *       {@code lootingAllowed}（略奪あり。承諾戦争のみ）の戦争ではコンテナ保護も同様に通さない。</li>
 *   <li><b>ドロップ抑制</b> — 終戦後に復元される予定のチャンクで壊されたブロックは
 *       ドロップさせない（{@code WarZoneListener}）。復元と合わせて二重取り（複製）になるため。</li>
 *   <li><b>復元</b> — 戦争が ACTIVE になった時点で {@code {war_rollback_queue}} に予約を入れ、
 *       終戦フックで CoreProtect の {@code performRollback} を実行する。</li>
 * </ol>
 *
 * <h2>ホットパスの原則</h2>
 * <p>リスナーから毎イベント呼ばれる判定はすべて volatile な不変 Map/Set の参照1回で始まり、
 * <b>平時（対象の戦争が無いとき）は isEmpty 相当の即 return</b> で抜ける。
 * 集合の再計算は5秒毎の非同期ポーリングと終戦フックでだけ行う。
 * {@link WarManager} には状態遷移の観測フックが終戦分しか無いため、開戦（ACTIVE 遷移）は
 * DB の {@code {wars}} を直接ポーリングして拾う（status 索引つきの軽い SELECT が5秒に1回）。
 *
 * <h2>CoreProtect の使い方（バイトコード検証済みの事実）</h2>
 * <ul>
 *   <li>{@code performRollback} の restrictUsers は<b>プレイヤー名</b>。UUID を渡すと対象0件で
 *       空振りし、CoreProtect の user テーブルにゴミ行が入る。</li>
 *   <li>actionList はブロックが {@code [0, 1]}（0=break, 1=place）。3 は kill、4 が container。
 *       通常戦争は {@code [0,1]} のみ、演習（practiceMode）は {@code [0,1,4]} で全復元する。</li>
 *   <li>time は「現在からの遡り秒数」。radius は X/Z のみを制限し、Y は無制限。</li>
 *   <li>restrictUsers / actionList は CoreProtect 内部で<b>破壊的に変更される</b>
 *       （空なら要素を add、常に removeIf）。必ず可変な ArrayList を渡すこと。</li>
 * </ul>
 *
 * <h2>既知の制限</h2>
 * <ul>
 *   <li>予約に記録するのはプレイヤー<b>名</b>なので、改名すると追跡が切れる（確定版 §7）。
 *       保険として実行時にも参戦国の国民名を引き直して合成する。</li>
 *   <li>復元範囲は領土チャンク集合を覆う外接矩形。領土が飛び地状だと矩形内の非領土チャンクも
 *       復元対象に入るが、そこでの敵参戦者の編集は戦争中のものに限られるため許容する。</li>
 *   <li>演習モードでチェストごと壊すと、散らばった中身と復元された中身が重複し得る
 *       （CoreProtect はチェスト破壊時に中身も記録するため）。演習は運営立ち会いが前提。</li>
 * </ul>
 *
 * <p>CoreProtect は softdepend。未導入のサーバーでは復元だけが実行されず（予約は PENDING のまま
 * 残り、起動時に警告が出る）、保護解除・ドロップ抑制はそのまま動く。
 */
public class WarRestoreManager {
   /** リスナーの static 判定用。プラグイン有効化時に1度だけ入る。未生成なら全判定が false。 */
   private static volatile WarRestoreManager instance;

   /** ポーリング間隔（tick）。5秒。 */
   private static final long POLL_INTERVAL_TICKS = 100L;

   /**
    * 復元の遡り秒数に足す余白。時計ずれや ACTIVE 遷移直後の破壊を取りこぼさないため。
    * 開戦前の当事国領土は保護されていて敵は編集できないので、広めに取っても巻き戻し過ぎない。
    */
   private static final int ROLLBACK_TIME_MARGIN_SECONDS = 60;

   private final NationPlugin plugin;
   /** {@code ProtectionListener} が TNT に焼き付ける着火者 UUID と同じキー。 */
   private final NamespacedKey tntOwnerKey;

   /** 領土国 ID → その領土でブロック保護を解除する相手（敵側参戦国の ID 集合）。平時は空。 */
   private volatile Map<Integer, Set<Integer>> breakSuspended = Map.of();
   /** 領土国 ID → その領土でコンテナ保護を解除する相手。lootingAllowed の戦争だけ入る。 */
   private volatile Map<Integer, Set<Integer>> lootSuspended = Map.of();
   /** 領土国 ID → その領土での編集が終戦後に巻き戻されるプレイヤーの所属国 ID 集合。ドロップ抑制用。 */
   private volatile Map<Integer, Set<Integer>> restoreActors = Map.of();

   /** このプロセスで予約 INSERT を済ませた戦争 ID。毎ポーリングで同じ INSERT を繰り返さないため。 */
   private final Set<Integer> queuedWarIds = ConcurrentHashMap.newKeySet();

   public WarRestoreManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.tntOwnerKey = new NamespacedKey(plugin, "tnt_owner");
      instance = this;
      plugin.getWarManager().registerWarEndHook(this::onWarEnd);
      Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refresh, 20L, POLL_INTERVAL_TICKS);
      Bukkit.getScheduler().runTaskAsynchronously(plugin, this::warnPendingAtStartup);
   }

   // ==================================================================
   // リスナー向けの static 判定（ホットパス。平時は参照1回で false）
   // ==================================================================

   /**
    * その領土でのブロック破壊・設置を、このプレイヤーに対して許すか。
    * true = ACTIVE な protectionOff の戦争があり、プレイヤーが敵側参戦国の国民。
    */
   public static boolean isBreakSuspended(int territoryNationId, Player player) {
      WarRestoreManager m = instance;
      return m != null && m.isEnemyIn(m.breakSuspended, territoryNationId, player.getUniqueId());
   }

   /**
    * その領土のコンテナを、このプレイヤーに対して開放するか。
    * ブロックの解除（{@link #isBreakSuspended}）とは別フラグで、
    * lootingAllowed（略奪あり。承諾戦争のみ）の戦争だけが対象。
    */
   public static boolean isLootingSuspended(int territoryNationId, Player player) {
      WarRestoreManager m = instance;
      return m != null && m.isEnemyIn(m.lootSuspended, territoryNationId, player.getUniqueId());
   }

   /**
    * その領土のブロックを、この爆発（TNT）に対して壊させるか。
    * 着火者は {@code ProtectionListener} が起爆時に焼き付けた UUID から引く。
    * 着火者を特定できない爆発（クリーパー等）は解除しない（保護のまま）。
    */
   public static boolean isExplosionSuspended(int territoryNationId, Entity exploder) {
      WarRestoreManager m = instance;
      if (m == null || m.breakSuspended.isEmpty()) {
         return false;
      }

      UUID owner = m.readTntOwner(exploder);
      return owner != null && m.isEnemyIn(m.breakSuspended, territoryNationId, owner);
   }

   /** 終戦後に復元される予定のチャンクがこのサーバー上に1つでもあるか。WarZoneListener の早抜け用。 */
   public static boolean anyRestorePlanned() {
      WarRestoreManager m = instance;
      return m != null && !m.restoreActors.isEmpty();
   }

   /** その領土国のチャンクが終戦後の復元対象か（操作者を問わない粗い判定。爆発のドロップ抑制用）。 */
   public static boolean isRollbackPlanned(int territoryNationId) {
      WarRestoreManager m = instance;
      return m != null && m.restoreActors.containsKey(territoryNationId);
   }

   /**
    * その領土でこのプレイヤーが壊したブロックが終戦後に復元される（＝ドロップさせてはいけない）か。
    * 通常戦争は敵側参戦国の国民、演習（全復元）は両陣営の国民が対象になる。
    */
   public static boolean isDropSuppressed(int territoryNationId, Player player) {
      WarRestoreManager m = instance;
      return m != null && m.isEnemyIn(m.restoreActors, territoryNationId, player.getUniqueId());
   }

   private boolean isEnemyIn(Map<Integer, Set<Integer>> map, int territoryNationId, UUID actor) {
      if (map.isEmpty()) {
         return false;
      }

      Set<Integer> actors = map.get(territoryNationId);
      if (actors == null) {
         return false;
      }

      int nationId = this.plugin.getNationManager().getPlayerNationId(actor);
      return nationId != -1 && actors.contains(nationId);
   }

   /** {@code ProtectionListener} と同じ流儀で TNT の着火者を読む。無ければ getSource()。 */
   private UUID readTntOwner(Entity exploder) {
      if (!(exploder instanceof TNTPrimed tnt)) {
         return null;
      }

      String stored = tnt.getPersistentDataContainer().get(this.tntOwnerKey, PersistentDataType.STRING);
      if (stored != null) {
         try {
            return UUID.fromString(stored);
         } catch (IllegalArgumentException e) {
            this.plugin.getLogger().warning("WarRestoreManager: " + e.getMessage());
         }
      }

      return tnt.getSource() instanceof Player igniter ? igniter.getUniqueId() : null;
   }

   // ==================================================================
   // 解除集合の再計算（5秒毎の非同期ポーリング＋終戦フック）
   // ==================================================================

   /**
    * ACTIVE な戦争を DB から読み直して解除集合を作り直す。<b>非同期スレッドで呼ぶこと。</b>
    * 対象の戦争が無ければ全集合が空になり、リスナー側は即 return に戻る。
    */
   private void refresh() {
      ConfigManager cfg = this.plugin.getConfigManager();
      List<War> wars = this.loadRelevantActiveWars();
      Map<Integer, Set<Integer>> breakMap = new HashMap<>();
      Map<Integer, Set<Integer>> lootMap = new HashMap<>();
      Map<Integer, Set<Integer>> restoreMap = new HashMap<>();
      List<War> queueTargets = new ArrayList<>();

      for (War war : wars) {
         WarRules rules = war.getRules();
         if (rules == null) {
            continue;
         }

         Set<Integer> attackerSide = sideNations(war, true);
         Set<Integer> defenderSide = sideNations(war, false);
         if (cfg.warProtectionBreakEnabled && rules.protectionOff()) {
            cross(breakMap, attackerSide, defenderSide);
         }

         if (cfg.warProtectionBreakEnabled && rules.lootingAllowed()) {
            cross(lootMap, attackerSide, defenderSide);
         }

         if (cfg.warAutoRollbackEnabled && (rules.protectionOff() || rules.practiceMode())) {
            if (rules.practiceMode()) {
               // 演習は全復元なので、両陣営どちらの国民の編集も巻き戻し対象＝ドロップ抑制対象
               Set<Integer> all = new HashSet<>(attackerSide);
               all.addAll(defenderSide);

               for (int nationId : all) {
                  restoreMap.computeIfAbsent(nationId, k -> new HashSet<>()).addAll(all);
               }
            } else {
               cross(restoreMap, attackerSide, defenderSide);
            }

            if (!this.queuedWarIds.contains(war.getId())) {
               queueTargets.add(war);
            }
         }
      }

      this.breakSuspended = deepImmutable(breakMap);
      this.lootSuspended = deepImmutable(lootMap);
      this.restoreActors = deepImmutable(restoreMap);

      if (!queueTargets.isEmpty()) {
         // チャンクのキャッシュ（TerritoryManager）はメインスレッド専有なので、範囲の採取だけ同期で行う
         try {
            Bukkit.getScheduler().runTask(this.plugin, () -> this.snapshotQueueDrafts(queueTargets));
         } catch (IllegalPluginAccessException ignored) {
            // プラグイン無効化中。次の起動時のポーリングで拾い直す。
         }
      }
   }

   /** protection_off / looting_allowed / practice_mode のどれかが立っている ACTIVE な戦争。 */
   private List<War> loadRelevantActiveWars() {
      List<War> wars = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(WarManager.WAR_SELECT + " WHERE status = 'ACTIVE' AND (protection_off = 1 OR looting_allowed = 1 OR practice_mode = 1)")
         );
      ) {
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            wars.add(WarManager.readWar(rs, this.plugin.getConfigManager()));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("保護解除対象の戦争の読み込みに失敗しました: " + e.getMessage());
         return List.of();
      }

      for (War war : wars) {
         war.getAttackerHelpers().addAll(this.plugin.getWarManager().loadHelperIds(war.getId(), "ATTACKER"));
         war.getDefenderHelpers().addAll(this.plugin.getWarManager().loadHelperIds(war.getId(), "DEFENDER"));
      }

      return wars;
   }

   private static Set<Integer> sideNations(War war, boolean attackerSide) {
      Set<Integer> nations = new HashSet<>();
      nations.add(attackerSide ? war.getAttackerId() : war.getDefenderId());
      nations.addAll(attackerSide ? war.getAttackerHelpers() : war.getDefenderHelpers());
      return nations;
   }

   /** a の各国の領土で b を、b の各国の領土で a を解除する（相互）。 */
   private static void cross(Map<Integer, Set<Integer>> map, Set<Integer> a, Set<Integer> b) {
      for (int nationId : a) {
         map.computeIfAbsent(nationId, k -> new HashSet<>()).addAll(b);
      }

      for (int nationId : b) {
         map.computeIfAbsent(nationId, k -> new HashSet<>()).addAll(a);
      }
   }

   private static Map<Integer, Set<Integer>> deepImmutable(Map<Integer, Set<Integer>> map) {
      if (map.isEmpty()) {
         return Map.of();
      }

      Map<Integer, Set<Integer>> out = new HashMap<>();

      for (Map.Entry<Integer, Set<Integer>> entry : map.entrySet()) {
         out.put(entry.getKey(), Set.copyOf(entry.getValue()));
      }

      return Map.copyOf(out);
   }

   // ==================================================================
   // 復元予約（{war_rollback_queue} への INSERT）
   // ==================================================================

   /** 予約1行ぶんの下書き。範囲はメインスレッドで採取し、名前解決と INSERT は非同期で行う。 */
   private record QueueDraft(
      int warId, int nationId, String world, int minCx, int minCz, int maxCx, int maxCz,
      int chunkCount, Set<Integer> actorNations, String startedAt
   ) {
   }

   /**
    * ACTIVE になったばかりの戦争の当事国領土を採取して予約の下書きを作る（メインスレッド）。
    * 3台が同時に走っても、UNIQUE(war_id, nation_id, world) で1行しか入らない。
    */
   private void snapshotQueueDrafts(List<War> targets) {
      List<QueueDraft> drafts = new ArrayList<>();

      for (War war : targets) {
         WarRules rules = war.getRules();
         if (rules == null) {
            continue;
         }

         Set<Integer> attackerSide = sideNations(war, true);
         Set<Integer> defenderSide = sideNations(war, false);
         Set<Integer> all = new HashSet<>(attackerSide);
         all.addAll(defenderSide);
         String startedAt = war.getStartedAt() != null ? war.getStartedAt().toString() : LocalDateTime.now().toString();

         for (int nationId : all) {
            // 巻き戻すのは「その領土を敵として編集した側」。演習は全復元なので両陣営。
            Set<Integer> actors = rules.practiceMode() ? all : (attackerSide.contains(nationId) ? defenderSide : attackerSide);

            for (Map.Entry<String, int[]> entry : this.chunkBoxes(nationId).entrySet()) {
               int[] box = entry.getValue();
               drafts.add(new QueueDraft(
                  war.getId(), nationId, entry.getKey(), box[0], box[1], box[2], box[3], box[4], Set.copyOf(actors), startedAt
               ));
            }
         }

         this.queuedWarIds.add(war.getId());
      }

      if (!drafts.isEmpty()) {
         this.runAsync(() -> this.insertQueueRows(drafts));
      }
   }

   /** その国の領土チャンクをワールドごとに外接矩形へまとめる。値は {minCx, minCz, maxCx, maxCz, チャンク数}。 */
   private Map<String, int[]> chunkBoxes(int nationId) {
      Map<String, int[]> boxes = new HashMap<>();

      for (String key : this.plugin.getTerritoryManager().getChunkKeys(nationId)) {
         int j = key.lastIndexOf(',');
         int i = key.lastIndexOf(',', j - 1);
         if (i <= 0 || j <= i) {
            continue;
         }

         String world;
         int cx;
         int cz;
         try {
            world = key.substring(0, i);
            cx = Integer.parseInt(key.substring(i + 1, j));
            cz = Integer.parseInt(key.substring(j + 1));
         } catch (NumberFormatException e) {
            continue;
         }

         int[] box = boxes.get(world);
         if (box == null) {
            boxes.put(world, new int[]{cx, cz, cx, cz, 1});
         } else {
            box[0] = Math.min(box[0], cx);
            box[1] = Math.min(box[1], cz);
            box[2] = Math.max(box[2], cx);
            box[3] = Math.max(box[3], cz);
            box[4]++;
         }
      }

      return boxes;
   }

   /** 予約行を書く（非同期）。UNIQUE 違反 = 他サーバーが先に登録済みなので握り潰す。 */
   private void insertQueueRows(List<QueueDraft> drafts) {
      String insert = "INSERT INTO {war_rollback_queue} (war_id, nation_id, world, min_chunk_x, min_chunk_z,"
         + " max_chunk_x, max_chunk_z, chunk_count, enemy_names, actor_nations, started_at, state, created_at)"
         + " VALUES (?,?,?,?,?,?,?,?,?,?,?,'PENDING',?)";

      for (QueueDraft draft : drafts) {
         String enemyNames = String.join(",", this.resolveNames(draft.actorNations()));
         String actorNations = joinIds(draft.actorNations());

         try (
            Connection conn = this.plugin.getDatabaseManager().getConnection();
            PreparedStatement ps = conn.prepareStatement(this.sql(insert));
         ) {
            ps.setInt(1, draft.warId());
            ps.setInt(2, draft.nationId());
            ps.setString(3, draft.world());
            ps.setInt(4, draft.minCx());
            ps.setInt(5, draft.minCz());
            ps.setInt(6, draft.maxCx());
            ps.setInt(7, draft.maxCz());
            ps.setInt(8, draft.chunkCount());
            ps.setString(9, enemyNames);
            ps.setString(10, actorNations);
            ps.setString(11, draft.startedAt());
            ps.setString(12, LocalDateTime.now().toString());
            ps.executeUpdate();
            this.plugin.getLogger().info(
               "[戦争復元] 予約しました (war=" + draft.warId() + " nation=" + draft.nationId() + " world=" + draft.world()
                  + " chunks=" + draft.chunkCount() + " players=" + (enemyNames.isEmpty() ? 0 : enemyNames.split(",").length) + ")"
            );
         } catch (SQLException e) {
            // UNIQUE(war_id, nation_id, world) 違反 = 他サーバーが先に予約した。想定内。
         }
      }
   }

   /**
    * 国 ID 集合 → その国民のプレイヤー名一覧。
    * 名前はこのサーバーの usercache から引くため、一度も来ていないプレイヤーは解決できない。
    * その取りこぼしは実行時の {@link #mergeUsers} が実行サーバー側の usercache で補う。
    */
   private List<String> resolveNames(Set<Integer> nationIds) {
      Set<String> names = new LinkedHashSet<>();

      for (int nationId : nationIds) {
         for (UUID member : this.plugin.getNationManager().getNationMembers(nationId)) {
            String name = Bukkit.getOfflinePlayer(member).getName();
            if (name != null && !name.isBlank()) {
               names.add(name);
            }
         }
      }

      return new ArrayList<>(names);
   }

   private static String joinIds(Set<Integer> ids) {
      StringBuilder sb = new StringBuilder();

      for (int id : ids) {
         if (sb.length() > 0) {
            sb.append(',');
         }

         sb.append(id);
      }

      return sb.toString();
   }

   // ==================================================================
   // 終戦フックと復元の実行
   // ==================================================================

   /** 終戦フック（全終戦経路・全サーバーで発火）。メインスレッド。 */
   private void onWarEnd(War war, int winnerId) {
      if (!war.isDbBacked()) {
         return; // 旧フロー（features.war-rules-gui=false）の戦争は保護解除も復元も対象外
      }

      this.queuedWarIds.remove(war.getId());
      // 解除集合を即座に作り直す（5秒のポーリングを待つと、終戦直後の数秒だけ保護が抜けたままになる）
      this.runAsync(this::refresh);
      if (!this.plugin.getConfigManager().warAutoRollbackEnabled) {
         return; // 予約は PENDING のまま残る。必要なら /n admin war rollback <warId> で手動実行
      }

      WarRules rules = war.getRules();
      if (rules == null || !(rules.protectionOff() || rules.practiceMode())) {
         return;
      }

      final int warId = war.getId();
      this.runAsync(() -> this.executeRows(warId, null, false));
   }

   /**
    * PENDING の復元予約を実行する（管理コマンド用の公開 API。ユニット F が
    * {@code /n admin war rollback <warId>} から呼ぶ）。
    *
    * <p>実行できるのは対象ワールドを持っているサーバーだけ。戦争がまだ進行中なら拒否する。
    *
    * @param warId    対象の戦争 ID
    * @param reporter 結果の通知先。null ならコンソールログのみ
    */
   public void executePending(int warId, CommandSender reporter) {
      this.runAsync(() -> this.executeRows(warId, reporter, true));
   }

   /**
    * PENDING の復元予約を破棄する（公開 API。ユニット F が forceend の keep 側などから呼ぶ）。
    * 破棄した予約は再実行できない（CoreProtect のログ自体は残るので、最後は cp コマンドで戻せる）。
    *
    * @param warId 対象の戦争 ID
    * @param actor 操作者。null ならシステム起因として記録する
    */
   public void discard(int warId, CommandSender actor) {
      this.runAsync(() -> {
         int rows = this.executeUpdate("UPDATE {war_rollback_queue} SET state = 'DISCARDED' WHERE war_id = ? AND state = 'PENDING'", warId);
         UUID actorUuid = actor instanceof Player p ? p.getUniqueId() : null;
         this.recordEvent(warId, "ROLLBACK_DISCARD", actorUuid, "{\"rows\":" + rows + "}", true);
         this.report(actor, "[戦争] 戦争 #" + warId + " の復元予約 " + Math.max(0, rows) + " 件を破棄しました。", NamedTextColor.YELLOW);
      });
   }

   /** 読み戻した予約1行。 */
   private record QueueRow(
      int id, int nationId, String world, int minCx, int minCz, int maxCx, int maxCz,
      int chunkCount, String enemyNames, String actorNations, String startedAt
   ) {
   }

   /**
    * 対象戦争の PENDING 行のうち、このサーバーがワールドを持つものを実行する（非同期スレッド）。
    *
    * <p>ワールドは3台で重複して持たないので、同じ行を2台が実行することはない。
    * 実行後に state を DONE へ進める前に落ちた場合は PENDING が残り、起動時警告から
    * 手動で再実行する（CoreProtect のロールバックは同範囲への再実行でほぼ冪等）。
    */
   private void executeRows(int warId, CommandSender reporter, boolean manual) {
      WarRow warRow = this.loadWarRow(warId);
      if (warRow == null) {
         this.report(reporter, "[戦争] 戦争 #" + warId + " が見つかりません。", NamedTextColor.RED);
         return;
      }

      if ("SCHEDULED".equals(warRow.status) || "PREPARING".equals(warRow.status) || "ACTIVE".equals(warRow.status)) {
         this.report(reporter, "[戦争] 戦争 #" + warId + " はまだ進行中のため復元できません。", NamedTextColor.RED);
         return;
      }

      List<QueueRow> pending = this.loadPendingRows(warId);
      if (pending.isEmpty()) {
         if (manual) {
            this.report(reporter, "[戦争] 戦争 #" + warId + " に PENDING の復元予約はありません。", NamedTextColor.YELLOW);
         }

         return;
      }

      List<QueueRow> local = new ArrayList<>();

      for (QueueRow row : pending) {
         if (Bukkit.getWorld(row.world()) != null) {
            local.add(row);
         }
      }

      if (local.isEmpty()) {
         if (manual) {
            this.report(
               reporter,
               "[戦争] 戦争 #" + warId + " の対象ワールドはこのサーバーにありません。ワールドを持つサーバーで実行してください。",
               NamedTextColor.YELLOW
            );
         }

         return;
      }

      if (Bukkit.getPluginManager().getPlugin("CoreProtect") == null) {
         this.plugin.getLogger().warning("[戦争復元] CoreProtect が見つからないため実行できません (war=" + warId + ")。予約は PENDING のまま残します。");
         this.report(reporter, "[戦争] CoreProtect が見つからないため復元できません。", NamedTextColor.RED);
         return;
      }

      boolean practice = warRow.practiceMode;
      int done = 0;

      for (QueueRow row : local) {
         World world = Bukkit.getWorld(row.world());
         if (world == null) {
            continue;
         }

         LocalDateTime started = parseDateTime(row.startedAt() != null ? row.startedAt() : warRow.startedAt);
         if (started == null) {
            this.plugin.getLogger().warning("[戦争復元] 開戦時刻を読めないため実行しません (war=" + warId + " queue=" + row.id() + ")。");
            continue;
         }

         long elapsed = Duration.between(started, LocalDateTime.now()).getSeconds() + ROLLBACK_TIME_MARGIN_SECONDS;
         int seconds = (int)Math.min(Integer.MAX_VALUE, Math.max(1L, elapsed));
         List<String> users = this.mergeUsers(row);
         if (users.isEmpty()) {
            this.plugin.getLogger().warning(
               "[戦争復元] 対象プレイヤー名を1件も解決できないため実行しません (war=" + warId + " queue=" + row.id() + ")。予約は PENDING のまま残します。"
            );
            continue;
         }

         // CoreProtect は restrictUsers / actionList を内部で書き換えるため、必ず可変リストを渡す
         List<Integer> actions = new ArrayList<>(practice ? List.of(0, 1, 4) : List.of(0, 1));
         int minBx = row.minCx() << 4;
         int maxBx = (row.maxCx() << 4) + 15;
         int minBz = row.minCz() << 4;
         int maxBz = (row.maxCz() << 4) + 15;
         int centerX = (minBx + maxBx) >> 1;
         int centerZ = (minBz + maxBz) >> 1;
         // radius は X/Z のみ制限（Y は無制限）。外接矩形を必ず覆うように大きい側へ寄せる
         int radius = Math.max(Math.max(centerX - minBx, maxBx - centerX), Math.max(centerZ - minBz, maxBz - centerZ));
         Location center = new Location(world, centerX + 0.5, 64.0, centerZ + 0.5);
         this.plugin.getLogger().info(
            "[戦争復元] 実行します (war=" + warId + " queue=" + row.id() + " nation=" + row.nationId() + " world=" + row.world()
               + " chunks=" + row.chunkCount() + " time=" + seconds + "s radius=" + radius
               + " center=(" + centerX + "," + centerZ + ") actions=" + actions + " players=" + users.size()
               + " 対象: " + String.join(", ", users) + ")"
         );
         this.recordEvent(
            warId, "ROLLBACK_START", null,
            "{\"queue\":" + row.id() + ",\"nation\":" + row.nationId() + ",\"world\":\"" + row.world() + "\",\"chunks\":" + row.chunkCount()
               + ",\"players\":" + users.size() + ",\"time\":" + seconds + ",\"radius\":" + radius + ",\"practice\":" + practice + "}",
            true
         );
         List<String[]> result;
         try {
            result = CoreProtectBridge.rollback(seconds, new ArrayList<>(users), actions, radius, center);
         } catch (LinkageError e) {
            // softdepend なのに API のクラス構成が想定と違う場合。予約は残して手動対応へ
            this.plugin.getLogger().warning("[戦争復元] CoreProtect API の呼び出しに失敗しました: " + e);
            this.recordEvent(warId, "ROLLBACK_END", null, "{\"queue\":" + row.id() + ",\"changes\":-1}", true);
            this.report(reporter, "[戦争] CoreProtect API の呼び出しに失敗しました。コンソールログを確認してください。", NamedTextColor.RED);
            return;
         }

         int changes = result == null ? -1 : result.size();
         this.recordEvent(warId, "ROLLBACK_END", null, "{\"queue\":" + row.id() + ",\"changes\":" + changes + "}", true);
         if (changes < 0) {
            // API が無効（isEnabled=false / APIVersion<9）だと null が返る。予約は残す
            this.plugin.getLogger().warning("[戦争復元] CoreProtect API が利用できませんでした (war=" + warId + " queue=" + row.id() + ")。予約は PENDING のまま残します。");
            continue;
         }

         this.plugin.getLogger().info("[戦争復元] 完了 (war=" + warId + " queue=" + row.id() + " 変更 " + changes + " 件)");
         this.executeUpdate("UPDATE {war_rollback_queue} SET state = 'DONE' WHERE id = ? AND state = 'PENDING'", row.id());
         done++;
      }

      if (done > 0 || manual) {
         this.report(reporter, "[戦争] 戦争 #" + warId + " の復元を " + done + " 件実行しました。", NamedTextColor.GREEN);
      }
   }

   /**
    * 予約に記録した名前と、実行サーバーの usercache で引き直した参戦国国民の名前を合成する。
    * 予約したサーバーに一度も来ていないプレイヤーの取りこぼしを実行側で補うため。
    */
   private List<String> mergeUsers(QueueRow row) {
      Set<String> users = new LinkedHashSet<>();
      if (row.enemyNames() != null && !row.enemyNames().isBlank()) {
         for (String name : row.enemyNames().split(",")) {
            if (!name.isBlank()) {
               users.add(name.trim());
            }
         }
      }

      if (row.actorNations() != null && !row.actorNations().isBlank()) {
         Set<Integer> nationIds = new HashSet<>();

         for (String id : row.actorNations().split(",")) {
            try {
               nationIds.add(Integer.parseInt(id.trim()));
            } catch (NumberFormatException ignored) {
            }
         }

         users.addAll(this.resolveNames(nationIds));
      }

      return new ArrayList<>(users);
   }

   // ==================================================================
   // 起動時のリカバリ（自動実行はしない）
   // ==================================================================

   /**
    * 終戦済みなのに PENDING が残っている予約（終戦処理の途中でサーバーが落ちた等）を警告する。
    * 自動では実行しない。ワールドを持つサーバーの OP が {@code /n admin war rollback <warId>} で実行するか、
    * 不要なら forceend の keep（{@link #discard}）で破棄する。
    */
   private void warnPendingAtStartup() {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT q.war_id, COUNT(*) AS pending_rows FROM {war_rollback_queue} q"
                  + " JOIN {wars} w ON w.id = q.war_id"
                  + " WHERE q.state = 'PENDING' AND w.status IN ('ENDED','CANCELLED') GROUP BY q.war_id"
            )
         );
      ) {
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            int warId = rs.getInt("war_id");
            this.plugin.getLogger().warning(
               "[戦争復元] 戦争 #" + warId + " の復元予約 " + rs.getInt("pending_rows")
                  + " 件が未実行のまま残っています（終戦処理中にサーバーが落ちた可能性）。自動実行はしません。"
                  + "対象ワールドを持つサーバーで /n admin war rollback " + warId + " を実行してください。"
            );
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("復元予約の確認に失敗しました: " + e.getMessage());
      }
   }

   // ==================================================================
   // DB ヘルパーと小物
   // ==================================================================

   private record WarRow(String status, boolean practiceMode, String startedAt) {
   }

   private WarRow loadWarRow(int warId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT status, practice_mode, started_at FROM {wars} WHERE id = ?"));
      ) {
         ps.setInt(1, warId);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? new WarRow(rs.getString("status"), rs.getInt("practice_mode") != 0, rs.getString("started_at")) : null;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("戦争の読み込みに失敗しました (war=" + warId + "): " + e.getMessage());
         return null;
      }
   }

   private List<QueueRow> loadPendingRows(int warId) {
      List<QueueRow> rows = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT id, nation_id, world, min_chunk_x, min_chunk_z, max_chunk_x, max_chunk_z, chunk_count,"
                  + " enemy_names, actor_nations, started_at FROM {war_rollback_queue} WHERE war_id = ? AND state = 'PENDING' ORDER BY id"
            )
         );
      ) {
         ps.setInt(1, warId);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            rows.add(new QueueRow(
               rs.getInt("id"),
               rs.getInt("nation_id"),
               rs.getString("world"),
               rs.getInt("min_chunk_x"),
               rs.getInt("min_chunk_z"),
               rs.getInt("max_chunk_x"),
               rs.getInt("max_chunk_z"),
               rs.getInt("chunk_count"),
               rs.getString("enemy_names"),
               rs.getString("actor_nations"),
               rs.getString("started_at")
            ));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("復元予約の読み込みに失敗しました (war=" + warId + "): " + e.getMessage());
      }

      return rows;
   }

   /** 任意の UPDATE。影響行数を返す（失敗は -1）。 */
   private int executeUpdate(String template, Object... params) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(template));
      ) {
         for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
         }

         return ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("復元予約の更新に失敗しました: " + e.getMessage());
         return -1;
      }
   }

   private void recordEvent(int warId, String eventType, UUID actor, String detailJson, boolean sync) {
      if (this.plugin.getConfigManager().warLoggingEnabled) {
         this.plugin.getWarManager().getEventLog().record(warId, eventType, actor, detailJson, sync);
      }
   }

   /** 通知先へメッセージを送る（メインスレッドで）。null ならコンソールログに残すだけ。 */
   private void report(CommandSender target, String message, NamedTextColor color) {
      if (target == null) {
         this.plugin.getLogger().info(message);
         return;
      }

      try {
         Bukkit.getScheduler().runTask(this.plugin, () -> target.sendMessage(Component.text(message, color)));
      } catch (IllegalPluginAccessException e) {
         this.plugin.getLogger().info(message);
      }
   }

   private void runAsync(Runnable task) {
      try {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, task);
      } catch (IllegalPluginAccessException e) {
         // プラグイン無効化中はタスクを積めない。その場で実行する（WarEventLog と同じ流儀）。
         task.run();
      }
   }

   private static LocalDateTime parseDateTime(String text) {
      if (text == null || text.isBlank()) {
         return null;
      }

      try {
         return LocalDateTime.parse(text);
      } catch (DateTimeParseException e) {
         return null;
      }
   }

   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }

   /**
    * CoreProtect の型に触る唯一の場所。
    *
    * <p>CoreProtect は softdepend なので、未導入のサーバーでこのクラスが読み込まれると
    * NoClassDefFoundError になる。呼び出し側は必ず
    * {@code Bukkit.getPluginManager().getPlugin("CoreProtect") != null} を確認してから呼ぶこと。
    */
   private static final class CoreProtectBridge {
      private CoreProtectBridge() {
      }

      /**
       * CoreProtect 公式の作法（getAPI + isEnabled + APIVersion &gt;= 9）で API を取り、ロールバックを実行する。
       *
       * @return CoreProtect が変更した行の一覧。API が使えないときは null
       */
      static List<String[]> rollback(int seconds, List<String> users, List<Integer> actions, int radius, Location center) {
         if (!(Bukkit.getPluginManager().getPlugin("CoreProtect") instanceof net.coreprotect.CoreProtect coreProtect) || !coreProtect.isEnabled()) {
            return null;
         }

         net.coreprotect.CoreProtectAPI api = coreProtect.getAPI();
         if (api == null || !api.isEnabled() || api.APIVersion() < 9) {
            return null;
         }

         return api.performRollback(seconds, users, null, null, null, actions, radius, center);
      }
   }
}
