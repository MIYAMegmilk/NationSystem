package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;

/**
 * 戦争の全遷移を {@code {war_events}} へ記録する。
 *
 * <p>{@link LogManager} と同じ構造だが、こちらは表示用ではなく監査・巻き戻し用。
 * TERRITORY_TRANSFER のように「移転前の nation_id」を detail に含めておき、
 * revert 時にこのテーブルから復元する。
 *
 * <h2>同期と非同期</h2>
 * <p>書き込みは非同期が基本（メインスレッドを DB 待ちで止めない）。
 * FORCEEND / TERRITORY_TRANSFER のように「記録が確定してから次へ進みたい」遷移だけ
 * {@code sync=true} で呼ぶ。
 *
 * <h2>server 列</h2>
 * <p>3台（main / sigen / hub）のどこで起きた遷移かを残す。値は config の
 * {@code server-name}（トップレベル）から取り、空なら {@code "unknown"}。
 */
public class WarEventLog {
   private final NationPlugin plugin;
   private final String serverName;

   public WarEventLog(NationPlugin plugin) {
      this.plugin = plugin;
      String name = plugin.getConfig().getString("server-name", "");
      this.serverName = name == null || name.isBlank() ? "unknown" : name.trim();
   }

   /** config の {@code server-name}（空なら "unknown"）。 */
   public String serverName() {
      return this.serverName;
   }

   /** このサーバー（config の server-name）を server 列にして記録する。 */
   public void record(int warId, String eventType, UUID actor, String detailJson, boolean sync) {
      this.record(warId, this.serverName, eventType, actor, detailJson, sync);
   }

   /**
    * 戦争イベントを1件記録する。
    *
    * @param warId      対象の戦争 ID
    * @param server     どのサーバーで起きたか（main / sigen / hub）
    * @param eventType  遷移名（DECLARE / FORCEEND / TERRITORY_TRANSFER / ROLLBACK_START など）
    * @param actor      操作したプレイヤー。システム起因の遷移は null
    * @param detailJson 付帯情報（JSON 文字列）。null 可
    * @param sync       true なら呼び出しスレッドで書き切ってから返る
    */
   public void record(int warId, String server, String eventType, UUID actor, String detailJson, boolean sync) {
      if (sync) {
         this.insert(warId, server, eventType, actor, detailJson);
         return;
      }

      try {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.insert(warId, server, eventType, actor, detailJson));
      } catch (IllegalPluginAccessException e) {
         // プラグイン無効化中はタスクを積めない。記録を落とすより、その場で書いてしまう。
         this.insert(warId, server, eventType, actor, detailJson);
      }
   }

   private void insert(int warId, String server, String eventType, UUID actor, String detailJson) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("INSERT INTO {war_events} (war_id, server, event_type, actor_uuid, detail, created_at) VALUES (?,?,?,?,?,?)")
         );
      ) {
         ps.setInt(1, warId);
         ps.setString(2, server);
         ps.setString(3, eventType);
         ps.setString(4, actor != null ? actor.toString() : null);
         ps.setString(5, detailJson);
         ps.setString(6, LocalDateTime.now().toString());
         ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("戦争イベントの記録に失敗しました (war=" + warId + " type=" + eventType + "): " + e.getMessage());
      }
   }

   /**
    * その戦争のイベントを古い順にすべて返す。
    *
    * <p>各行は {@code {id, server, event_type, actor_uuid, detail, created_at}} の6要素。
    * actor_uuid / detail は null のことがある。
    */
   public List<String[]> findByWar(int warId) {
      List<String[]> rows = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT id, server, event_type, actor_uuid, detail, created_at FROM {war_events} WHERE war_id = ? ORDER BY id")
         );
      ) {
         ps.setInt(1, warId);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            rows.add(new String[]{
               String.valueOf(rs.getLong("id")),
               rs.getString("server"),
               rs.getString("event_type"),
               rs.getString("actor_uuid"),
               rs.getString("detail"),
               rs.getString("created_at")
            });
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("戦争イベントの読み込みに失敗しました (war=" + warId + "): " + e.getMessage());
      }

      return rows;
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{war_events}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
