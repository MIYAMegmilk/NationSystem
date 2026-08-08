package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public class AllianceManager {
   private final NationPlugin plugin;
   private final Map<Integer, Alliance> allianceCache = new HashMap<>();
   private final Map<Integer, Integer> nationToAlliance = new HashMap<>();
   private final Map<Integer, Set<Integer>> invites = new HashMap<>();
   private final Map<UUID, Boolean> awaitingAllianceName = new HashMap<>();

   public AllianceManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   public void load() {
      this.allianceCache.clear();
      this.nationToAlliance.clear();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
      ) {
         ResultSet rs = stmt.executeQuery(this.sql("SELECT * FROM {alliances}"));

         while (rs.next()) {
            this.allianceCache.put(rs.getInt("id"), new Alliance(rs.getInt("id"), rs.getString("name"), rs.getInt("leader_nation_id")));
         }

         ResultSet rsMem = stmt.executeQuery(this.sql("SELECT * FROM {alliance_members}"));

         while (rsMem.next()) {
            int nId = rsMem.getInt("nation_id");
            int aId = rsMem.getInt("alliance_id");
            if (this.allianceCache.containsKey(aId)) {
               this.allianceCache.get(aId).addMember(nId);
               this.nationToAlliance.put(nId, aId);
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().severe("連合データの読み込みに失敗しました。連合が存在しない状態で起動します: " + e.getMessage());
      }
   }

   public void prepareAllianceCreation(Player player) {
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
      if (n != null && !this.nationToAlliance.containsKey(n.getId()) && n.getParentNationId() == -1) {
         this.awaitingAllianceName.put(player.getUniqueId(), true);
         player.sendMessage(Component.text("[連合] 作成したい連合名をチャットに入力してください。", NamedTextColor.GREEN));
      } else {
         player.sendMessage(Component.text("連合を作成できる条件を満たしていません。", NamedTextColor.RED));
      }
   }

   public void createAlliance(Player player, String name) {
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
      if (n != null) {
         try (
            Connection conn = this.plugin.getDatabaseManager().getConnection();
            PreparedStatement ps = conn.prepareStatement(this.sql("INSERT INTO {alliances} (name, leader_nation_id, created_at) VALUES (?,?,?)"), 1);
         ) {
            ps.setString(1, name);
            ps.setInt(2, n.getId());
            ps.setString(3, LocalDateTime.now().toString());
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            if (rs.next()) {
               int id = rs.getInt(1);
               Alliance a = new Alliance(id, name, n.getId());
               this.allianceCache.put(id, a);
               this.addNationToAllianceDB(n.getId(), id);
               Bukkit.broadcast(Component.text("【連合結成】 ", NamedTextColor.AQUA).append(Component.text("新たな連合「" + name + "」が誕生しました！", NamedTextColor.WHITE)));
            }
         } catch (SQLException var13) {
            player.sendMessage(Component.text("その名前は既に使われています。", NamedTextColor.RED));
         }
      }
   }

   public void inviteNation(Player leader, String targetName) {
      Nation n = this.plugin.getNationManager().getNationByLeader(leader.getUniqueId());
      Integer aId = n != null ? this.nationToAlliance.get(n.getId()) : null;
      if (aId != null && this.allianceCache.get(aId).getLeaderNationId() == n.getId()) {
         this.plugin.getNationManager().getNationByName(targetName).ifPresentOrElse(target -> {
            if (target.getParentNationId() == -1 && !this.nationToAlliance.containsKey(target.getId())) {
               this.invites.computeIfAbsent(target.getId(), k -> new HashSet<>()).add(aId);
               leader.sendMessage(Component.text(target.getName() + " へ連合招待を送信しました。", NamedTextColor.GREEN));
               Player targetL = Bukkit.getPlayer(target.getLeaderUUID());
               if (targetL != null) {
                  targetL.sendMessage(Component.text("連合「" + this.allianceCache.get(aId).getName() + "」から招待が届きました。GUIから確認してください。", NamedTextColor.AQUA));
               }
            } else {
               leader.sendMessage(Component.text("その国は招待できません。", NamedTextColor.RED));
            }
         }, () -> leader.sendMessage(Component.text("対象の国が見つかりません。", NamedTextColor.RED)));
      } else {
         leader.sendMessage(Component.text("連合の盟主のみ招待可能です。", NamedTextColor.RED));
      }
   }

   public void joinAlliance(Player leader, int allianceId) {
      Nation n = this.plugin.getNationManager().getNationByLeader(leader.getUniqueId());
      if (n != null && this.invites.getOrDefault(n.getId(), new HashSet<>()).contains(allianceId)) {
         this.addNationToAllianceDB(n.getId(), allianceId);
         this.invites.get(n.getId()).remove(allianceId);
         Alliance a = this.allianceCache.get(allianceId);
         String allianceName = a != null ? a.getName() : "連合";
         Component joinMsg = Component.text("[連合] " + n.getName() + " が連合「" + allianceName + "」に加入しました！", NamedTextColor.AQUA);

         for (Player p : Bukkit.getOnlinePlayers()) {
            int playerNationId = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
            if (playerNationId != -1) {
               if (playerNationId == n.getId()) {
                  p.sendMessage(Component.text("我々の国家は連合「" + allianceName + "」に加入しました！", NamedTextColor.AQUA));
               } else if (a != null && a.getMemberNationIds().contains(playerNationId)) {
                  p.sendMessage(joinMsg);
               }
            }
         }
      }
   }

   public void leaveOrDisband(Player leader) {
      Nation n = this.plugin.getNationManager().getNationByLeader(leader.getUniqueId());
      Integer aId = n != null ? this.nationToAlliance.get(n.getId()) : null;
      if (aId != null) {
         Alliance a = this.allianceCache.get(aId);
         if (a.getLeaderNationId() == n.getId()) {
            try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
               try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {alliance_members} WHERE alliance_id = ?"))) {
                  ps.setInt(1, a.getId());
                  ps.executeUpdate();
               }

               try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {alliances} WHERE id = ?"))) {
                  ps.setInt(1, a.getId());
                  ps.executeUpdate();
               }

               for (int mid : a.getMemberNationIds()) {
                  this.nationToAlliance.remove(mid);
               }

               this.allianceCache.remove(a.getId());
               Bukkit.broadcast(Component.text("連合「" + a.getName() + "」は解散しました。", NamedTextColor.AQUA));
            } catch (SQLException var20) {
               this.plugin.getLogger().warning("AllianceManager: " + var20.getMessage());
            }
         } else {
            try (
               Connection conn = this.plugin.getDatabaseManager().getConnection();
               PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {alliance_members} WHERE nation_id = ?"));
            ) {
               ps.setInt(1, n.getId());
               ps.executeUpdate();
               this.nationToAlliance.remove(n.getId());
               a.removeMember(n.getId());
               leader.sendMessage(Component.text("連合を脱退しました。", NamedTextColor.YELLOW));
            } catch (SQLException var16) {
               this.plugin.getLogger().warning("AllianceManager: " + var16.getMessage());
            }
         }
      }
   }

   public void sendAllianceChat(Player s, String msg) {
      int nid = this.plugin.getNationManager().getPlayerNationId(s.getUniqueId());
      Integer aid = this.nationToAlliance.get(nid);
      if (aid != null) {
         Alliance a = this.allianceCache.get(aid);
         Component c = Component.text("[連合:" + a.getName() + "] ", NamedTextColor.AQUA).append(Component.text(s.getName() + ": " + msg, NamedTextColor.WHITE));

         for (int mid : a.getMemberNationIds()) {
            for (Player p : Bukkit.getOnlinePlayers()) {
               if (this.plugin.getNationManager().isPlayerInNation(p, mid)) {
                  p.sendMessage(c);
               }
            }
         }
      }
   }

   private void addNationToAllianceDB(int nid, int aid) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("INSERT OR REPLACE INTO {alliance_members} (nation_id, alliance_id) VALUES (?,?)"));
      ) {
         ps.setInt(1, nid);
         ps.setInt(2, aid);
         ps.executeUpdate();
         this.nationToAlliance.put(nid, aid);
         if (this.allianceCache.containsKey(aid)) {
            this.allianceCache.get(aid).addMember(nid);
         }
      } catch (SQLException var11) {
         this.plugin.getLogger().warning("AllianceManager: " + var11.getMessage());
      }
   }

   public Collection<Alliance> getAllAlliances() {
      return this.allianceCache.values();
   }

   public Integer getNationAllianceId(int nid) {
      return this.nationToAlliance.get(nid);
   }

   public Alliance getAlliance(int id) {
      return this.allianceCache.get(id);
   }

   public Set<Integer> getInvitesForNation(int nid) {
      return this.invites.getOrDefault(nid, new HashSet<>());
   }

   public Map<Integer, Set<Integer>> getAllInvites() {
      return this.invites;
   }

   public Map<UUID, Boolean> getAwaitingAllianceName() {
      return this.awaitingAllianceName;
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{nations}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
