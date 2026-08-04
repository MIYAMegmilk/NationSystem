package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.bossbar.BossBar.Color;
import net.kyori.adventure.bossbar.BossBar.Overlay;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

public class CrimeManager {
   private final NationPlugin plugin;
   private final Map<UUID, Long> criminalTimers = new ConcurrentHashMap<>();
   private final Map<UUID, BossBar> bossBars = new HashMap<>();
   private final String TEAM_CRIMINAL = "nation_criminal";
   private final String TEAM_WANTED = "nation_wanted";

   public CrimeManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.setupTeams();
      this.startCheckTask();
   }

   private void setupTeams() {
      Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
      Team cTeam = board.getTeam("nation_criminal");
      if (cTeam == null) {
         cTeam = board.registerNewTeam("nation_criminal");
      }

      cTeam.color(NamedTextColor.RED);
      cTeam.prefix(Component.text("[盗賊] ", NamedTextColor.RED));
      Team wTeam = board.getTeam("nation_wanted");
      if (wTeam == null) {
         wTeam = board.registerNewTeam("nation_wanted");
      }

      wTeam.color(NamedTextColor.DARK_RED);
      wTeam.prefix(Component.text("☠ 指名手配 ", NamedTextColor.DARK_RED));
   }

   public void setCriminal(Player player, int nationId) {
      UUID uuid = player.getUniqueId();
      long expiry = System.currentTimeMillis() + this.plugin.getConfigManager().crimeCriminalDurationSeconds * 1000L;
      if (this.criminalTimers.containsKey(uuid)) {
         this.criminalTimers.put(uuid, expiry);
      } else {
         this.criminalTimers.put(uuid, expiry);
         Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
         player.setScoreboard(board);
         if (this.getEscapeCount(uuid) < this.plugin.getConfigManager().crimeWantedEscapeCount) {
            board.getTeam("nation_criminal").addEntry(player.getName());
            player.playerListName(Component.text("☠ " + player.getName(), NamedTextColor.RED));
         }

         BossBar bar = this.bossBars.get(uuid);
         if (bar == null) {
            bar = BossBar.bossBar(Component.text(formatRemaining(this.plugin.getConfigManager().crimeCriminalDurationSeconds), NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.PROGRESS);
            player.showBossBar(bar);
            this.bossBars.put(uuid, bar);
         }

         player.sendMessage(Component.text("[!] 窃盗により盗賊状態になりました。位置が通知されています。", NamedTextColor.RED));
         this.notifyNation(player, nationId);
      }
   }

   private void notifyNation(Player player, int nationId) {
      Nation nation = this.plugin.getNationManager().getNation(nationId);
      if (nation != null) {
         Component alertMsg = Component.text("[警告] 領土内で窃盗が発生！ 犯人: " + player.getName(), NamedTextColor.RED);
         String coords = "(位置: " + player.getLocation().getBlockX() + ", " + player.getLocation().getBlockY() + ", " + player.getLocation().getBlockZ() + ")";

         for (Player p : Bukkit.getOnlinePlayers()) {
            Integer locId = this.plugin.getTerritoryManager().getNationAt(p.getLocation().getChunk());
            if (locId != null && locId == nationId || nation.getLeaderUUID().equals(p.getUniqueId())) {
               p.sendMessage(alertMsg);
               p.sendMessage(Component.text(coords, NamedTextColor.GRAY));
            }
         }
      }
   }

   private void startCheckTask() {
      Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         long now = System.currentTimeMillis();

         for (Entry<UUID, Long> entry : this.criminalTimers.entrySet()) {
            UUID uuid = entry.getKey();
            long expiry = entry.getValue();
            Player player = Bukkit.getPlayer(uuid);
            if (now > expiry) {
               this.handleEscapeSuccess(uuid);
            } else if (player != null && this.bossBars.containsKey(uuid)) {
               this.updateBossBar(player, expiry);
            }
         }
      }, 20L, 20L);
   }

   /** ボスバー用の残り時間表示。 */
   private static String formatRemaining(long remainingSecs) {
      long s = Math.max(0L, remainingSecs);
      return String.format("盗賊状態: 残り %02d:%02d", s / 60L, s % 60L);
   }

   private void updateBossBar(Player player, long expiry) {
      BossBar bar = this.bossBars.get(player.getUniqueId());
      if (bar != null) {
         long remainingSecs = (expiry - System.currentTimeMillis()) / 1000L;
         bar.name(
            Component.text(formatRemaining(remainingSecs), NamedTextColor.RED).decorate(TextDecoration.BOLD)
         );
         bar.progress(Math.max(0.0F, Math.min(1.0F, (float)remainingSecs / this.plugin.getConfigManager().crimeCriminalDurationSeconds)));
      }
   }

   private void handleEscapeSuccess(UUID uuid) {
      this.criminalTimers.remove(uuid);
      this.incrementEscapeCount(uuid);
      Player player = Bukkit.getPlayer(uuid);
      BossBar bar = this.bossBars.remove(uuid);
      if (player != null) {
         if (bar != null) {
            player.hideBossBar(bar);
         }

         player.sendMessage(Component.text("逃走に成功しました！", NamedTextColor.GREEN));
         this.refreshPlayerStatus(player);
      }
   }

   public void resetCriminalStatus(UUID uuid) {
      this.criminalTimers.remove(uuid);
      BossBar bar = this.bossBars.remove(uuid);
      Player player = Bukkit.getPlayer(uuid);
      if (player != null && bar != null) {
         player.hideBossBar(bar);
      }

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET escape_count = 0, extra_bounty = 0 WHERE uuid = ?"));
      ) {
         ps.setString(1, uuid.toString());
         ps.executeUpdate();
      } catch (SQLException var12) {
         this.plugin.getLogger().warning("犯罪状態のリセットに失敗しました (" + uuid + "): " + var12.getMessage());
      }

      if (player != null) {
         Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
         Team cTeam = board.getTeam("nation_criminal");
         Team wTeam = board.getTeam("nation_wanted");
         if (cTeam != null) {
            cTeam.removeEntry(player.getName());
         }

         if (wTeam != null) {
            wTeam.removeEntry(player.getName());
         }

         player.playerListName(null);
         player.displayName(null);
         player.sendMessage(Component.text("討伐されたため、犯罪履歴がリセットされました。", NamedTextColor.GREEN));
      }
   }

   public void refreshPlayerStatus(Player player) {
      int escapes = this.getEscapeCount(player.getUniqueId());
      Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
      Team cTeam = board.getTeam("nation_criminal");
      Team wTeam = board.getTeam("nation_wanted");
      if (cTeam != null) {
         cTeam.removeEntry(player.getName());
      }

      if (wTeam != null) {
         wTeam.removeEntry(player.getName());
      }

      if (escapes >= this.plugin.getConfigManager().crimeWantedEscapeCount) {
         if (wTeam != null) {
            wTeam.addEntry(player.getName());
         }

         player.playerListName(Component.text("☠ 指名手配 " + player.getName(), NamedTextColor.DARK_RED));
      } else {
         player.playerListName(null);
         player.displayName(null);
      }
   }

   public void incrementEscapeCount(UUID uuid) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("INSERT INTO {player_stats} (uuid, escape_count) VALUES (?, 1) ON CONFLICT(uuid) DO UPDATE SET escape_count = escape_count + 1")
         );
      ) {
         ps.setString(1, uuid.toString());
         ps.executeUpdate();
      } catch (SQLException var10) {
         this.plugin.getLogger().warning("逃走回数の加算に失敗しました (" + uuid + "): " + var10.getMessage());
      }
   }

   public int getEscapeCount(UUID uuid) {
      try {
         int var5;
         try (
            Connection conn = this.plugin.getDatabaseManager().getConnection();
            PreparedStatement ps = conn.prepareStatement(this.sql("SELECT escape_count FROM {player_stats} WHERE uuid = ?"));
         ) {
            ps.setString(1, uuid.toString());
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
               return 0;
            }

            var5 = rs.getInt("escape_count");
         }

         return var5;
      } catch (SQLException var10) {
         this.plugin.getLogger().warning("逃走回数の取得に失敗しました (" + uuid + "): " + var10.getMessage());
         return 0;
      }
   }

   public double getTotalBounty(UUID uuid) {
      int escapes = this.getEscapeCount(uuid);
      double extra = 0.0;

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT extra_bounty FROM {player_stats} WHERE uuid = ?"));
      ) {
         ps.setString(1, uuid.toString());
         ResultSet rs = ps.executeQuery();
         if (rs.next()) {
            extra = rs.getDouble("extra_bounty");
         }
      } catch (SQLException var13) {
         this.plugin.getLogger().warning("懸賞金の取得に失敗しました (" + uuid + "): " + var13.getMessage());
      }

      return (escapes > 0
            ? this.plugin.getConfigManager().crimeInitialBounty + escapes * this.plugin.getConfigManager().crimeIncreasePerEscape
            : 0.0)
         + extra;
   }

   public void addExtraBounty(UUID uuid, double amount) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("INSERT INTO {player_stats} (uuid, extra_bounty) VALUES (?, ?) ON CONFLICT(uuid) DO UPDATE SET extra_bounty = extra_bounty + ?")
         );
      ) {
         ps.setString(1, uuid.toString());
         ps.setDouble(2, amount);
         ps.setDouble(3, amount);
         ps.executeUpdate();
      } catch (SQLException var12) {
         this.plugin.getLogger().warning("懸賞金の加算に失敗しました (" + uuid + "): " + var12.getMessage());
      }
   }

   public boolean isCriminal(UUID uuid) {
      return this.criminalTimers.containsKey(uuid);
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{nations}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
