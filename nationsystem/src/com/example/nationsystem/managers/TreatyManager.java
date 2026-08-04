package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.models.Nation;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public class TreatyManager {
   private final NationPlugin plugin;
   private final Map<Integer, Integer> pendingWins = new HashMap<>();
   private final Map<Integer, TreatyManager.TreatySession> activeSessions = new HashMap<>();
   private final Map<UUID, Integer> awaitingAmount = new HashMap<>();
   private final Map<Integer, List<Integer>> pendingHelpers = new HashMap<>();

   public TreatyManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   private void load() {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
         ResultSet rs = stmt.executeQuery(this.sql("SELECT * FROM {pending_treaties}"));
      ) {
         while (rs.next()) {
            this.pendingWins.put(rs.getInt(1), rs.getInt(2));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().severe("講和権（pending_treaties）の読み込みに失敗しました。勝者の講和権が失われた状態で起動します: " + e.getMessage());
      }
   }

   public void addPendingWin(int w, int l) {
      this.addPendingWin(w, l, new ArrayList<>());
   }

   public void addPendingWin(int w, int l, List<Integer> helpers) {
      this.pendingWins.put(w, l);
      this.pendingHelpers.put(w, new ArrayList<>(helpers));

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("INSERT OR REPLACE INTO {pending_treaties} VALUES (?,?)"));
      ) {
         ps.setInt(1, w);
         ps.setInt(2, l);
         ps.executeUpdate();
      } catch (SQLException var12) {
         this.plugin.getLogger().warning("TreatyManager: " + var12.getMessage());
      }
   }

   public void startNegotiationFromGUI(Player wL) {
      Nation w = this.plugin.getNationManager().getNationByLeader(wL.getUniqueId());
      if (w != null && this.pendingWins.containsKey(w.getId())) {
         TreatyManager.TreatySession s = this.activeSessions.computeIfAbsent(this.pendingWins.get(w.getId()), k -> {
            TreatyManager.TreatySession session = new TreatyManager.TreatySession(w.getId(), k);
            session.loserHelpers.addAll(this.pendingHelpers.getOrDefault(w.getId(), new ArrayList<>()));
            return session;
         });
         this.plugin.getGuiManager().openTreatySelectionGUI(wL, this.plugin.getNationManager().getNation(s.loserId), s);
      }
   }

   public void prepareMoneyProposal(Player winner) {
      Nation wNation = this.plugin.getNationManager().getNationByLeader(winner.getUniqueId());
      if (wNation != null && this.pendingWins.containsKey(wNation.getId())) {
         this.awaitingAmount.put(winner.getUniqueId(), this.pendingWins.get(wNation.getId()));
         winner.sendMessage(Component.text("[条約] 賠償金額をチャットに入力してください。", NamedTextColor.YELLOW));
      }
   }

   public void startNegotiation(Player winner, double money, boolean colony) {
      // 賠償金にも NaN / 負数を入れさせない（NationManager.isValidAmount と同じ理由）
      if (money != 0.0 && !NationManager.isValidAmount(money)) {
         winner.sendMessage(Component.text("無効な金額です。", NamedTextColor.RED));
         return;
      }

      Nation wNation = this.plugin.getNationManager().getNationByLeader(winner.getUniqueId());
      if (wNation != null) {
         Integer lId = this.pendingWins.get(wNation.getId());
         if (lId != null) {
            TreatyManager.TreatySession s = this.activeSessions.get(lId);
            if (s == null) {
               s = new TreatyManager.TreatySession(wNation.getId(), lId);
               s.loserHelpers.addAll(this.pendingHelpers.getOrDefault(wNation.getId(), new ArrayList<>()));
               this.activeSessions.put(lId, s);
            }

            s.moneyRequest = money;
            s.colonyRequest = colony;
            Player loserL = Bukkit.getPlayer(this.plugin.getNationManager().getNation(lId).getLeaderUUID());
            if (loserL != null) {
               this.plugin.getGuiManager().openTreatyDecisionGUI(loserL, s);
            }

            winner.sendMessage(Component.text("条約案を送信しました。回答を待っています...", NamedTextColor.GREEN));
         }
      }
   }

   public void executeTreaty(int loserId, boolean accept) {
      TreatyManager.TreatySession s = this.activeSessions.get(loserId);
      if (s != null) {
         Nation winner = this.plugin.getNationManager().getNation(s.winnerId);
         Nation loser = this.plugin.getNationManager().getNation(s.loserId);
         if (accept) {
            this.finalFinalize(s, winner, loser);
         } else {
            s.refusalCount++;
            if (s.colonyRequest) {
               s.colonizationRefused = true;
            } else {
               s.indemnityRefused = true;
            }

            Bukkit.broadcast(Component.text("【交渉決裂】 ", NamedTextColor.RED).append(Component.text(loser.getName() + " は提案を拒否しました！", NamedTextColor.WHITE)));
            Player winL = Bukkit.getPlayer(winner.getLeaderUUID());
            if (winL != null) {
               this.plugin.getGuiManager().openTreatySelectionGUI(winL, loser, s);
            }
         }
      }
   }

   private void finalFinalize(TreatyManager.TreatySession s, Nation winner, Nation loser) {
      if (s.colonyRequest) {
         loser.setParentNationId(winner.getId());
         loser.setColonizedAt(LocalDateTime.now());
         this.plugin.getNationManager().saveNationEconomicData(loser);
         Bukkit.broadcast(Component.text("【条約成立】 ", NamedTextColor.GOLD).append(Component.text(loser.getName() + " は属領となりました。", NamedTextColor.WHITE)));

         for (int helperId : s.loserHelpers) {
            Nation helper = this.plugin.getNationManager().getNation(helperId);
            if (helper != null) {
               helper.setParentNationId(winner.getId());
               helper.setColonizedAt(LocalDateTime.now());
               this.plugin.getNationManager().saveNationEconomicData(helper);
               Bukkit.broadcast(
                  ((TextComponent)Component.text("【条約成立】 援軍に参戦した ", NamedTextColor.GOLD).append(Component.text(helper.getName(), NamedTextColor.YELLOW)))
                     .append(Component.text(" も属領となりました。", NamedTextColor.WHITE))
               );
            }
         }
      } else {
         double avail = loser.getBalance();
         double paid = Math.min(s.moneyRequest, avail);
         loser.setBalance(avail - paid);
         this.distributeWarLoot(winner, paid);
         if (paid < s.moneyRequest) {
            loser.setDebt(loser.getDebt() + (s.moneyRequest - paid));
         }

         this.plugin.getNationManager().saveNationEconomicData(loser);
         Bukkit.broadcast(Component.text("【条約成立】 ", NamedTextColor.GOLD).append(Component.text("賠償金の支払いが国庫より行われました。", NamedTextColor.WHITE)));
         double helperFine = s.moneyRequest * 0.5;

         for (int helperIdx : s.loserHelpers) {
            Nation helper = this.plugin.getNationManager().getNation(helperIdx);
            if (helper != null) {
               double hAvail = helper.getBalance();
               double hPaid = Math.min(helperFine, hAvail);
               helper.setBalance(hAvail - hPaid);
               this.distributeWarLoot(winner, hPaid);
               if (hPaid < helperFine) {
                  helper.setDebt(helper.getDebt() + (helperFine - hPaid));
               }

               this.plugin.getNationManager().saveNationEconomicData(helper);
               Bukkit.broadcast(
                  ((TextComponent)Component.text("【条約成立】 援軍に参戦した ", NamedTextColor.GOLD).append(Component.text(helper.getName(), NamedTextColor.YELLOW)))
                     .append(Component.text(" は50%の賠償金（" + String.format("%,.0f", helperFine) + "円）を負担しました。", NamedTextColor.WHITE))
               );
            }
         }
      }

      this.activeSessions.remove(loser.getId());
      this.pendingWins.remove(winner.getId());
      this.deleteWinDB(winner.getId());
   }

   private void distributeWarLoot(Nation winner, double amount) {
      List<NationManager.Contributor> top = this.plugin.getNationManager().getTopContributors(winner.getId(), 3);
      double dist = 0.0;
      double[] ratios = new double[]{
         this.plugin.getConfigManager().lootShare1st, this.plugin.getConfigManager().lootShare2nd, this.plugin.getConfigManager().lootShare3rd
      };

      for (int i = 0; i < Math.min(top.size(), 3); i++) {
         double share = amount * ratios[i];
         EconomyHook.getEconomy().depositPlayer(Bukkit.getOfflinePlayer(top.get(i).uuid()), share);
         dist += share;
         Player p = Bukkit.getPlayer(top.get(i).uuid());
         if (p != null) {
            p.sendMessage(Component.text("[戦利金] " + String.format("%,.0f", share) + "円 を受領。", NamedTextColor.GOLD));
         }
      }

      winner.setBalance(winner.getBalance() + (amount - dist));
      this.plugin.getNationManager().saveNationEconomicData(winner);
   }

   private void deleteWinDB(int id) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {pending_treaties} WHERE winner_id = ?"));
      ) {
         ps.setInt(1, id);
         ps.executeUpdate();
      } catch (SQLException var10) {
         this.plugin.getLogger().warning("TreatyManager: " + var10.getMessage());
      }
   }

   public boolean hasPendingWin(int id) {
      return this.pendingWins.containsKey(id);
   }

   public Map<UUID, Integer> getAwaitingAmount() {
      return this.awaitingAmount;
   }

   public static class TreatySession {
      public final int winnerId;
      public final int loserId;
      public double moneyRequest = 0.0;
      public boolean colonyRequest = false;
      public int refusalCount = 0;
      public boolean indemnityRefused = false;
      public boolean colonizationRefused = false;
      public final List<Integer> loserHelpers = new ArrayList<>();

      public TreatySession(int w, int l) {
         this.winnerId = w;
         this.loserId = l;
      }
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{nations}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
