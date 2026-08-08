package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.CasusBelli;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * 開戦事由（casus belli）の付与・消費・剥奪（2026-08-08 戦争システム再設計 §4 事由）。
 *
 * <p>事由の在庫はすべて {@code {casus_belli}} に置く。3台（main / hub / sigen）の
 * どこで死んでも・どこで宣戦しても同じ在庫が見えるようにするため。消費は
 * {@code applyBalanceDelta} と同じ「条件付き UPDATE の影響行数=1」で排他するので、
 * 2台が同時に同じ事由で宣戦しても片方しか通らない。
 * 例外は相互戦闘除外の PvP ダメージ履歴だけで、これはサーバー単位のメモリに持つ
 * （毎ダメージで DB を叩けないし、殴られてから60秒以内にサーバーを跨いで殺される状況は
 * 実運用上ない前提）。
 *
 * <h2>PK 付与の悪用対策</h2>
 * <ul>
 *   <li>相互戦闘除外: 被害者が直近 window 秒（既定60）以内に加害者へダメージを与えていたら
 *       付与しない（乱闘・合意の上の戦闘は対象外。狩られただけの被害者だけが事由を得る）</li>
 *   <li>(加害者, 被害者) の UUID ペアは24時間に1件まで（同じ相手を殺し続けて量産させない）</li>
 *   <li>(獲得国, 対象国) の未消費在庫は3件まで</li>
 *   <li>加害者が今の国に入って72時間未満なら付与しない（帰化直後の工作員対策）。
 *       {@code joined_at} が NULL の既存国民は「猶予明け」として扱う（事由が付く側に倒す）</li>
 * </ul>
 *
 * <h2>未実装（既知の制限）</h2>
 * <ul>
 *   <li>間接キル（溶岩・落下など {@code getKiller()} が null になるもの）は拾わない（§5-10）</li>
 *   <li>期限切れの明示イベントは記録しない。{@code {casus_belli}} に状態列が無く、
 *       期限は付与イベントの detail（expiresAt）から追えるため</li>
 * </ul>
 */
public class CasusBelliManager {
   /** PvP ダメージ履歴の遅延掃除に入るエントリ数の目安。超えたら記録のついでに期限切れを一掃する。 */
   private static final int PVP_DAMAGE_SWEEP_THRESHOLD = 1000;

   private final NationPlugin plugin;
   private final WarEventLog eventLog;
   /**
    * PvP ダメージ履歴。「加害者UUID|被害者UUID」→ 記録時刻（{@link System#nanoTime}）。
    * 相互戦闘除外の判定にだけ使う。単調時計なので tick 遅延や時刻合わせの影響を受けない
    * （{@code lastAdvanceNanos} と同じ理由。OccupationManager 参照）。
    */
   private final ConcurrentHashMap<String, Long> pvpDamageNanos = new ConcurrentHashMap<>();

   public CasusBelliManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.eventLog = new WarEventLog(plugin);
      // 帰化猶予の判定に使う加入日時。既存の {player_stats} には無いのでここで足す。
      // DatabaseManager.addColumnIfMissing と同じく「既にあれば duplicate column で失敗」が正常系。
      this.ensureJoinedAtColumn();
   }

   private void ensureJoinedAtColumn() {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
      ) {
         stmt.execute("ALTER TABLE " + this.plugin.getDatabaseManager().table("player_stats") + " ADD COLUMN joined_at VARCHAR(32)");
      } catch (SQLException ignored) {
         // 既に列がある場合。想定内なので何もしない。
      }
   }

   // ---- 数値はすべて config（admin-overrides ではなく config.yml。演習で調整前提） ----

   /** PK による自動付与を有効にするか。キー {@code features.war-justification}（既定 false）。 */
   private boolean pkGrantEnabled() {
      return this.plugin.getConfig().getBoolean("features.war-justification", false);
   }

   /** 事由の有効期間（日）。キー {@code war.casus.expire-days}（既定 30 = 1ヶ月）。 */
   private int expireDays() {
      return Math.max(1, this.plugin.getConfig().getInt("war.casus.expire-days", 30));
   }

   /** 同一 (加害者, 被害者) ペアのデデュープ時間。キー {@code war.casus.dedupe-hours}（既定 24）。 */
   private int dedupeHours() {
      return Math.max(1, this.plugin.getConfig().getInt("war.casus.dedupe-hours", 24));
   }

   /** (獲得国, 対象国) ペアの未消費在庫上限。キー {@code war.casus.stock-limit}（既定 3）。 */
   private int stockLimit() {
      return Math.max(1, this.plugin.getConfig().getInt("war.casus.stock-limit", 3));
   }

   /** 帰化猶予（時間）。キー {@code war.casus.naturalization-grace-hours}（既定 72）。 */
   private int graceHours() {
      return Math.max(0, this.plugin.getConfig().getInt("war.casus.naturalization-grace-hours", 72));
   }

   /** 相互戦闘とみなす窓（秒）。キー {@code war.casus.mutual-combat-window-seconds}（既定 60）。 */
   private int mutualCombatWindowSeconds() {
      return Math.max(1, this.plugin.getConfig().getInt("war.casus.mutual-combat-window-seconds", 60));
   }

   // ---- 相互戦闘除外（PvP ダメージ履歴はこのサーバーのメモリだけに持つ） ----

   /**
    * PvP ダメージを記録する（CombatListener の MONITOR ハンドラから毎ダメージ呼ばれる）。
    *
    * <p>hot path なので Map への put 以上のことは基本しない。肥大対策として、
    * エントリ数が {@link #PVP_DAMAGE_SWEEP_THRESHOLD} を超えたときだけ期限切れを一掃する
    * （専用タイマーは立てない）。
    */
   public void recordPvpDamage(UUID damager, UUID victim) {
      if (damager == null || victim == null || damager.equals(victim)) {
         return;
      }

      long now = System.nanoTime();
      this.pvpDamageNanos.put(damager + "|" + victim, now);

      if (this.pvpDamageNanos.size() > PVP_DAMAGE_SWEEP_THRESHOLD) {
         long windowNanos = this.mutualCombatWindowSeconds() * 1_000_000_000L;
         this.pvpDamageNanos.values().removeIf(recorded -> now - recorded > windowNanos);
      }
   }

   /**
    * 「victim が killer に、直近 window 秒以内にダメージを与えていた」なら true。
    *
    * <p>判定は「victim が先に殴った側か」ではなく「victim → killer のダメージが window 内に
    * あるか」。乱闘では双方向に記録が付くので、どちらが死んでも事由なしになる（意図どおり。
    * 合意の上の戦闘は事由の対象外で、狩られただけの被害者だけが事由を得る）。
    */
   public boolean wasMutualCombat(UUID killer, UUID victim) {
      if (killer == null || victim == null) {
         return false;
      }

      Long recorded = this.pvpDamageNanos.get(victim + "|" + killer);
      if (recorded == null) {
         return false;
      }

      return System.nanoTime() - recorded <= this.mutualCombatWindowSeconds() * 1_000_000_000L;
   }

   // ---- 参照系 ----

   /** holder が target へ使える（未消費・期限内の）事由を1件以上持っているか。 */
   public boolean hasUsable(int holderNationId, int targetNationId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT 1 FROM {casus_belli} WHERE holder_nation_id = ? AND target_nation_id = ?"
                  + " AND consumed_war_id IS NULL AND expires_at > ? LIMIT 1"
            )
         );
      ) {
         ps.setInt(1, holderNationId);
         ps.setInt(2, targetNationId);
         ps.setString(3, LocalDateTime.now().toString());
         try (ResultSet rs = ps.executeQuery()) {
            return rs.next();
         }
      } catch (SQLException e) {
         // 読めないときは「無い」に倒す。事由なし＝承諾制へ落ちるだけで、一方的宣戦が誤発動するよりよい。
         this.plugin.getLogger().warning("開戦事由の確認に失敗しました (holder=" + holderNationId + " target=" + targetNationId + "): " + e.getMessage());
         return false;
      }
   }

   /** その国が持つ未消費・期限内の事由を期限の近い順に返す（宣戦 GUI の表示用）。 */
   public List<CasusBelli> listUsable(int holderNationId) {
      return this.select(
         "SELECT * FROM {casus_belli} WHERE holder_nation_id = ? AND consumed_war_id IS NULL AND expires_at > ? ORDER BY expires_at, id",
         ps -> {
            ps.setInt(1, holderNationId);
            ps.setString(2, LocalDateTime.now().toString());
         }
      );
   }

   /** 全国家の未消費・期限内の事由（管理コマンドの一覧用）。 */
   public List<CasusBelli> listAllUsable() {
      return this.select(
         "SELECT * FROM {casus_belli} WHERE consumed_war_id IS NULL AND expires_at > ? ORDER BY holder_nation_id, expires_at, id",
         ps -> ps.setString(1, LocalDateTime.now().toString())
      );
   }

   /** ID で1件引く。無ければ null。 */
   public CasusBelli findById(int casusId) {
      List<CasusBelli> rows = this.select("SELECT * FROM {casus_belli} WHERE id = ?", ps -> ps.setInt(1, casusId));
      return rows.isEmpty() ? null : rows.get(0);
   }

   // ---- 遷移系 ----

   /**
    * holder → target の事由を1件消費する（宣戦の成立時に WarManager が呼ぶ）。
    *
    * <p>期限の近いものから順に、条件付き UPDATE（未消費かつ期限内のときだけ書ける）を試す。
    * 影響行数が1になった事由だけが「この戦争で使われた」ことになるので、
    * 複数サーバーが同時に消費しても同じ事由が二重に使われることはない。
    *
    * @param warId この消費で成立する戦争の ID
    * @return 消費した事由の ID。使えるものが無ければ null
    */
   public Integer consume(int holderNationId, int targetNationId, int warId) {
      String now = LocalDateTime.now().toString();
      List<Integer> candidates = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT id FROM {casus_belli} WHERE holder_nation_id = ? AND target_nation_id = ?"
                  + " AND consumed_war_id IS NULL AND expires_at > ? ORDER BY expires_at, id"
            )
         );
      ) {
         ps.setInt(1, holderNationId);
         ps.setInt(2, targetNationId);
         ps.setString(3, now);
         try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
               candidates.add(rs.getInt("id"));
            }
         }

         for (int id : candidates) {
            try (
               PreparedStatement update = conn.prepareStatement(
                  this.sql("UPDATE {casus_belli} SET consumed_war_id = ? WHERE id = ? AND consumed_war_id IS NULL AND expires_at > ?")
               );
            ) {
               update.setInt(1, warId);
               update.setInt(2, id);
               update.setString(3, now);
               if (update.executeUpdate() == 1) {
                  this.eventLog.record(
                     warId,
                     "CASUS_CONSUME",
                     null,
                     "{\"casusId\":" + id + ",\"holder\":" + holderNationId + ",\"target\":" + targetNationId + "}",
                     false
                  );
                  return id;
               }
               // 影響行数0 = 候補を挙げた後に別サーバーが消費した。次の候補を試す。
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("開戦事由の消費に失敗しました (holder=" + holderNationId + " target=" + targetNationId + " war=" + warId + "): " + e.getMessage());
      }

      return null;
   }

   /**
    * 他国民による自国民 PK で、被害国に加害国への事由を付与する。
    *
    * <p>呼び出し元（CombatListener）で両者が別の国に所属していることは確認済みだが、
    * ここでも見直す（このメソッド単体で安全であるため）。
    *
    * @return 付与した事由の ID。フラグ OFF・悪用対策に引っかかった等で付与しなかったら 0
    */
   public int grantFromPk(UUID killer, UUID victim, int killerNationId, int victimNationId) {
      if (!this.pkGrantEnabled()) {
         return 0;
      }

      if (killer == null || victim == null || killer.equals(victim)) {
         return 0;
      }

      if (killerNationId <= 0 || victimNationId <= 0 || killerNationId == victimNationId) {
         return 0;
      }

      // (0) 相互戦闘除外: 被害者が直近 window 内に加害者へダメージを与えていたら付与しない。
      //     デデュープより前に見る。付与されなかった理由を運営が後から追えるよう {war_events} に残す。
      if (this.wasMutualCombat(killer, victim)) {
         this.eventLog.record(
            0,
            "CASUS_DENIED_MUTUAL",
            killer,
            "{\"killer\":\"" + killer + "\",\"victim\":\"" + victim + "\",\"holder\":" + victimNationId + ",\"target\":" + killerNationId + "}",
            false
         );
         return 0;
      }

      LocalDateTime now = LocalDateTime.now();

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         // (1) 同一ペアのデデュープ: 同じ相手を殺し続けても24時間に1件しか付かない。
         if (this.pkPairSeenSince(conn, killer, victim, now.minusHours(this.dedupeHours()).toString())) {
            return 0;
         }

         // (2) 在庫上限: (獲得国, 対象国) の未消費・期限内が上限に達していたら付与しない。
         if (this.countUsablePair(conn, victimNationId, killerNationId, now.toString()) >= this.stockLimit()) {
            return 0;
         }

         // (3) 帰化猶予: 加害者が今の国に入って間もないなら付与しない（工作員による量産対策）。
         //     joined_at が NULL（列を足す前からの国民）は猶予明けとして扱い、事由が付く側に倒す。
         if (this.isInNaturalizationGrace(conn, killer, now)) {
            return 0;
         }

         String expiresAt = now.plusDays(this.expireDays()).toString();
         int casusId = this.insert(conn, victimNationId, killerNationId, CasusBelli.Type.PK, killer, victim, now.toString(), expiresAt);
         if (casusId <= 0) {
            return 0;
         }

         this.eventLog.record(
            0,
            "CASUS_GRANT_PK",
            killer,
            "{\"casusId\":" + casusId + ",\"holder\":" + victimNationId + ",\"target\":" + killerNationId
               + ",\"victim\":\"" + victim + "\",\"expiresAt\":\"" + expiresAt + "\"}",
            false
         );
         return casusId;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("開戦事由の付与に失敗しました (killer=" + killer + " victim=" + victim + "): " + e.getMessage());
         return 0;
      }
   }

   /**
    * 管理者による手動付与（{@code /n admin casus grant}）。
    *
    * <p>PK 付与の悪用対策（デデュープ・在庫上限・帰化猶予）は通さない。権限と
    * confirm の二段確認で守られている管理操作であり、例外対応がそもそもの用途のため。
    *
    * @param reason 付与理由。監査のため {@code {war_events}} の detail に残す
    * @return 付与した事由の ID。失敗したら 0
    */
   public int grantByAdmin(CommandSender actor, int holderNationId, int targetNationId, String reason) {
      if (holderNationId <= 0 || targetNationId <= 0 || holderNationId == targetNationId) {
         return 0;
      }

      LocalDateTime now = LocalDateTime.now();
      String expiresAt = now.plusDays(this.expireDays()).toString();

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         int casusId = this.insert(conn, holderNationId, targetNationId, CasusBelli.Type.ADMIN, null, null, now.toString(), expiresAt);
         if (casusId <= 0) {
            return 0;
         }

         this.eventLog.record(
            0,
            "CASUS_GRANT_ADMIN",
            actor instanceof Player p ? p.getUniqueId() : null,
            "{\"casusId\":" + casusId + ",\"holder\":" + holderNationId + ",\"target\":" + targetNationId
               + ",\"actor\":\"" + this.escapeJson(actor.getName()) + "\",\"reason\":\"" + this.escapeJson(reason) + "\""
               + ",\"expiresAt\":\"" + expiresAt + "\"}",
            false
         );
         return casusId;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("開戦事由の手動付与に失敗しました (holder=" + holderNationId + " target=" + targetNationId + "): " + e.getMessage());
         return 0;
      }
   }

   /**
    * 事由を剥奪する（{@code /n admin casus revoke}）。未消費・期限内のものだけ。
    *
    * <p>行は消さず期限を現在時刻に書き換える（即失効）。消すと {@code {war_events}} から
    * 追うときに何を剥奪したのか分からなくなる。
    *
    * @return 剥奪できたら true。既に消費済み・期限切れ・存在しないなら false
    */
   public boolean revoke(CommandSender actor, int casusId) {
      String now = LocalDateTime.now().toString();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("UPDATE {casus_belli} SET expires_at = ? WHERE id = ? AND consumed_war_id IS NULL AND expires_at > ?")
         );
      ) {
         ps.setString(1, now);
         ps.setInt(2, casusId);
         ps.setString(3, now);
         if (ps.executeUpdate() != 1) {
            return false;
         }

         this.eventLog.record(
            0,
            "CASUS_REVOKE",
            actor instanceof Player p ? p.getUniqueId() : null,
            "{\"casusId\":" + casusId + ",\"actor\":\"" + this.escapeJson(actor.getName()) + "\"}",
            false
         );
         return true;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("開戦事由の剥奪に失敗しました (id=" + casusId + "): " + e.getMessage());
         return false;
      }
   }

   // ---- 内部 ----

   private boolean pkPairSeenSince(Connection conn, UUID killer, UUID victim, String since) throws SQLException {
      try (
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT 1 FROM {casus_belli} WHERE type = 'PK' AND killer_uuid = ? AND victim_uuid = ? AND created_at > ? LIMIT 1")
         );
      ) {
         ps.setString(1, killer.toString());
         ps.setString(2, victim.toString());
         ps.setString(3, since);
         try (ResultSet rs = ps.executeQuery()) {
            return rs.next();
         }
      }
   }

   private int countUsablePair(Connection conn, int holderNationId, int targetNationId, String now) throws SQLException {
      try (
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT COUNT(*) FROM {casus_belli} WHERE holder_nation_id = ? AND target_nation_id = ?"
                  + " AND consumed_war_id IS NULL AND expires_at > ?"
            )
         );
      ) {
         ps.setInt(1, holderNationId);
         ps.setInt(2, targetNationId);
         ps.setString(3, now);
         try (ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
         }
      }
   }

   private boolean isInNaturalizationGrace(Connection conn, UUID player, LocalDateTime now) throws SQLException {
      int hours = this.graceHours();
      if (hours == 0) {
         return false;
      }

      try (
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT joined_at FROM {player_stats} WHERE uuid = ?"));
      ) {
         ps.setString(1, player.toString());
         try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
               return false;
            }

            String joinedAt = rs.getString("joined_at");
            // NULL は joined_at を足す前からの国民。猶予明けとして扱う。
            return joinedAt != null && joinedAt.compareTo(now.minusHours(hours).toString()) > 0;
         }
      }
   }

   private int insert(
      Connection conn,
      int holderNationId,
      int targetNationId,
      CasusBelli.Type type,
      UUID killer,
      UUID victim,
      String createdAt,
      String expiresAt
   ) throws SQLException {
      try (
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "INSERT INTO {casus_belli} (holder_nation_id, target_nation_id, type, killer_uuid, victim_uuid, created_at, expires_at)"
                  + " VALUES (?,?,?,?,?,?,?)"
            ),
            Statement.RETURN_GENERATED_KEYS
         );
      ) {
         ps.setInt(1, holderNationId);
         ps.setInt(2, targetNationId);
         ps.setString(3, type.name());
         ps.setString(4, killer != null ? killer.toString() : null);
         ps.setString(5, victim != null ? victim.toString() : null);
         ps.setString(6, createdAt);
         ps.setString(7, expiresAt);
         ps.executeUpdate();

         try (ResultSet rs = ps.getGeneratedKeys()) {
            return rs.next() ? rs.getInt(1) : 0;
         }
      }
   }

   private List<CasusBelli> select(String template, CasusBelliManager.Binder binder) {
      List<CasusBelli> rows = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(template));
      ) {
         binder.bind(ps);
         try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
               rows.add(this.read(rs));
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("開戦事由の読み込みに失敗しました: " + e.getMessage());
      }

      return rows;
   }

   private CasusBelli read(ResultSet rs) throws SQLException {
      String killer = rs.getString("killer_uuid");
      String victim = rs.getString("victim_uuid");
      int consumedWarId = rs.getInt("consumed_war_id");
      boolean consumed = !rs.wasNull();
      String type = rs.getString("type");
      return new CasusBelli(
         rs.getInt("id"),
         rs.getInt("holder_nation_id"),
         rs.getInt("target_nation_id"),
         CasusBelli.Type.ADMIN.name().equals(type) ? CasusBelli.Type.ADMIN : CasusBelli.Type.PK,
         killer != null ? UUID.fromString(killer) : null,
         victim != null ? UUID.fromString(victim) : null,
         rs.getString("created_at"),
         rs.getString("expires_at"),
         consumed ? consumedWarId : null
      );
   }

   /** {@code {war_events}} の detail は JSON 文字列。手組みなので引用符と円記号だけ落とさず逃がす。 */
   private String escapeJson(String raw) {
      return raw == null ? "" : raw.replace("\\", "\\\\").replace("\"", "\\\"");
   }

   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }

   @FunctionalInterface
   private interface Binder {
      void bind(PreparedStatement ps) throws SQLException;
   }
}
