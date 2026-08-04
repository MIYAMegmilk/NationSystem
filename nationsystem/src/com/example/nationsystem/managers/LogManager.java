package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class LogManager {
   private final NationPlugin plugin;
   private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm");

   public LogManager(NationPlugin plugin) {
      this.plugin = plugin;
   }

   public void log(int nationId, String type, String content) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("INSERT INTO {nation_logs} (nation_id, log_type, content, `timestamp`) VALUES (?,?,?,?)"));
      ) {
         ps.setInt(1, nationId);
         ps.setString(2, type);
         ps.setString(3, content);
         ps.setString(4, LocalDateTime.now().format(this.formatter));
         ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家ログの記録に失敗しました (nation=" + nationId + " type=" + type + "): " + e.getMessage());
      }
   }

   public List<String> getNationLogs(int nationId, int limit) {
      List<String> logs = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT * FROM {nation_logs} WHERE nation_id = ? ORDER BY id DESC LIMIT ?"));
      ) {
         ps.setInt(1, nationId);
         ps.setInt(2, limit);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            String var8 = rs.getString("log_type");

            String typeEmoji = switch (var8) {
               case "WAR" -> "⚔";
               case "JOIN" -> "\ud83d\udc64";
               case "CRIME" -> "☠";
               case "MANUAL" -> "✍";
               case "ECON" -> "\ud83d\udcb0";
               default -> "•";
            };
            logs.add("<dark_gray>[" + rs.getString("timestamp") + "]</dark_gray> " + typeEmoji + " <white>" + rs.getString("content") + "</white>");
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家ログの読み込みに失敗しました: " + e.getMessage());
      }

      return logs;
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{nations}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
