package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.War;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

/**
 * 戦争状態の3台同期。
 *
 * <p>権威サーバーは置かず、各サーバーが {@code {wars}} を数秒おきにポーリングして
 * {@code version} 列が進んだ行だけをメインスレッドでキャッシュへ反映する（確定版 §2）。
 * 遷移そのものは各所の「条件付き UPDATE の影響行数=1」が排他するので、
 * ここは<b>読むだけ</b>。書き込みは一切しない。
 *
 * <h2>クエリ数</h2>
 * <p>毎回のポーリングは非終端（SCHEDULED / PREPARING / ACTIVE）の全件 SELECT が1本。
 * <b>戦争が1件も無ければクエリ1本で終わる。</b>差分があった戦争についてだけ
 * 参加国の読み直しが増え、追跡中の戦争が結果から消えたとき（他サーバーで終端まで
 * 進んだとき）だけ id 指定の読み直しが増える。
 *
 * <p>宣戦提案の期限切れ処理（{@link WarManager#sweepExpiredProposals}）は
 * 毎回ではなく {@value #PROPOSAL_SWEEP_EVERY} 回に1回だけ相乗りさせる。
 */
public class WarSyncManager {
   /** ポーリング間隔（tick）。60 tick = 3秒。 */
   private static final long POLL_PERIOD_TICKS = 60L;
   /** 何回のポーリングごとに提案の期限切れを掃くか。60 tick × 20 = 約1分。 */
   private static final int PROPOSAL_SWEEP_EVERY = 20;

   private final NationPlugin plugin;
   private final WarManager warManager;
   private BukkitTask task;
   private int pollCount;

   public WarSyncManager(NationPlugin plugin, WarManager warManager) {
      this.plugin = plugin;
      this.warManager = warManager;
   }

   /** ポーリングを開始する。DB 待ちでメインスレッドを止めないよう非同期タイマーで回す。 */
   public void start() {
      if (this.task == null) {
         this.task = Bukkit.getScheduler().runTaskTimerAsynchronously(this.plugin, this::poll, POLL_PERIOD_TICKS, POLL_PERIOD_TICKS);
      }
   }

   public void stop() {
      if (this.task != null) {
         this.task.cancel();
         this.task = null;
      }
   }

   /** 非同期スレッドで実行される。DB を読み、差分だけをメインスレッドへ渡す。 */
   private void poll() {
      try {
         Map<Integer, Long> known = this.warManager.dbWarVersions();
         List<War> fresh = this.fetchNonTerminal();
         List<WarSyncManager.SyncedWar> changed = new ArrayList<>();
         Set<Integer> seen = new HashSet<>();

         for (War war : fresh) {
            seen.add(war.getId());
            Long knownVersion = known.get(war.getId());
            if (knownVersion == null || knownVersion < war.getVersion()) {
               changed.add(new WarSyncManager.SyncedWar(
                  war,
                  this.warManager.loadHelperIds(war.getId(), "ATTACKER"),
                  this.warManager.loadHelperIds(war.getId(), "DEFENDER")
               ));
            }
         }

         // 追跡していたのに非終端の結果から消えた = 他サーバーで ENDED / CANCELLED まで進んだ。
         // 最終状態（勝者・終了時刻）を id で読み直してから片付けに回す。
         List<War> terminal = new ArrayList<>();

         for (Integer warId : known.keySet()) {
            if (!seen.contains(warId)) {
               War row = this.fetchById(warId);
               if (row != null) {
                  terminal.add(row);
               }
            }
         }

         if (!changed.isEmpty() || !terminal.isEmpty()) {
            Bukkit.getScheduler().runTask(this.plugin, () -> this.warManager.applySynced(changed, terminal));
         }
      } catch (RuntimeException e) {
         this.plugin.getLogger().warning("戦争同期のポーリングに失敗しました: " + e.getMessage());
      }

      if (++this.pollCount % PROPOSAL_SWEEP_EVERY == 0) {
         this.warManager.sweepExpiredProposals();
      }
   }

   private List<War> fetchNonTerminal() {
      List<War> wars = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.plugin.getDatabaseManager().sql(WarManager.WAR_SELECT + " WHERE status IN ('SCHEDULED','PREPARING','ACTIVE')")
         );
      ) {
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            wars.add(WarManager.readWar(rs, this.plugin.getConfigManager()));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("戦争一覧の読み込みに失敗しました: " + e.getMessage());
      }

      return wars;
   }

   private War fetchById(int warId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.plugin.getDatabaseManager().sql(WarManager.WAR_SELECT + " WHERE id = ?"));
      ) {
         ps.setInt(1, warId);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? WarManager.readWar(rs, this.plugin.getConfigManager()) : null;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("戦争の読み込みに失敗しました (war=" + warId + "): " + e.getMessage());
         return null;
      }
   }

   /**
    * ポーリングで見つかった差分1件。援軍の一覧も同じタイミングで読み直して、
    * メインスレッド側（{@link WarManager#applySynced}）が DB を触らずに済むようにする。
    */
   record SyncedWar(War war, List<Integer> attackerHelpers, List<Integer> defenderHelpers) {
   }
}
