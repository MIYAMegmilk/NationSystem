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
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public class NationManager {
   private final NationPlugin plugin;
   private final Map<Integer, Nation> cache = new HashMap<>();
   private final Map<UUID, Integer> citizenInvites = new ConcurrentHashMap<>();
   public final Map<UUID, Integer> awaitingDeposit = new ConcurrentHashMap<>();
   public final Map<UUID, Integer> awaitingRepayment = new ConcurrentHashMap<>();
   public final Map<UUID, Integer> awaitingManualLog = new ConcurrentHashMap<>();
   public final Map<UUID, Location> pendingFoundingLocations = new ConcurrentHashMap<>();
   public final Map<UUID, Integer> awaitingWithdraw = new ConcurrentHashMap<>();
   /**
    * プレイヤー -> 所属国ID のキャッシュ（未所属は -1）。
    * 領土内ではブロックを壊すたびに所属を引くため、毎回SELECTを投げると重い。
    * 更新経路は joinNation / quitNation / deleteNation の3つだけなので、そこで必ず入れ替える。
    */
   private final Map<UUID, Integer> playerNationCache = new ConcurrentHashMap<>();
   /** 解散待ち。値は要求した時刻(ms)。{@link #DISBAND_CONFIRM_MILLIS} を過ぎたら無効。 */
   public final Map<UUID, Long> pendingDisband = new ConcurrentHashMap<>();
   /** 解散確認の有効時間。 */
   public static final long DISBAND_CONFIRM_MILLIS = 60000L;

   public NationManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
      this.startCapCheckTask();
   }

   public void load() {
      this.cache.clear();
      this.playerNationCache.clear();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
         ResultSet rs = stmt.executeQuery("SELECT * FROM nations");
      ) {
         while (rs.next()) {
            Location loc = new Location(Bukkit.getWorld(rs.getString("core_world")), rs.getInt("core_x"), rs.getInt("core_y"), rs.getInt("core_z"));
            Nation n = new Nation(
               rs.getInt("id"),
               rs.getString("name"),
               UUID.fromString(rs.getString("leader_uuid")),
               LocalDateTime.parse(rs.getString("created_at")),
               rs.getInt("level"),
               loc,
               rs.getInt("parent_nation_id"),
               rs.getDouble("balance"),
               rs.getDouble("debt"),
               rs.getInt("war_wins"),
               rs.getString("colonized_at") != null ? LocalDateTime.parse(rs.getString("colonized_at")) : null,
               rs.getString("immune_until") != null ? LocalDateTime.parse(rs.getString("immune_until")) : null,
               rs.getString("cap_warn_since") != null ? LocalDateTime.parse(rs.getString("cap_warn_since")) : null
            );
            this.cache.put(n.getId(), n);
         }
      } catch (SQLException var12) {
         var12.printStackTrace();
      }
   }

   public boolean isPlayerInNation(Player player, int nationId) {
      return this.getPlayerNationId(player.getUniqueId()) == nationId;
   }

   public int getPlayerNationId(UUID u) {
      Integer cached = this.playerNationCache.get(u);
      if (cached != null) {
         return cached;
      }

      int loaded = this.loadPlayerNationId(u);
      this.playerNationCache.put(u, loaded);
      return loaded;
   }

   private int loadPlayerNationId(UUID u) {
      try {
         int var5;
         try (
            Connection conn = this.plugin.getDatabaseManager().getConnection();
            PreparedStatement ps = conn.prepareStatement("SELECT nation_id FROM player_stats WHERE uuid = ?");
         ) {
            ps.setString(1, u.toString());
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
               return -1;
            }

            var5 = rs.getInt("nation_id");
         }

         return var5;
      } catch (SQLException var10) {
         return -1;
      }
   }

   public int getMemberCount(int id) {
      try {
         int var5;
         try (
            Connection conn = this.plugin.getDatabaseManager().getConnection();
            PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM player_stats WHERE nation_id = ?");
         ) {
            ps.setInt(1, id);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
               return 0;
            }

            var5 = rs.getInt(1);
         }

         return var5;
      } catch (SQLException var10) {
         return 0;
      }
   }

   public List<UUID> getNationMembers(int id) {
      List<UUID> members = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement("SELECT uuid FROM player_stats WHERE nation_id = ?");
      ) {
         ps.setInt(1, id);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            members.add(UUID.fromString(rs.getString("uuid")));
         }
      } catch (SQLException var11) {
         this.plugin.getLogger().warning("NationManager: " + var11.getMessage());
      }

      return members;
   }

   public List<NationManager.Contributor> getTopContributors(int nationId, int limit) {
      List<NationManager.Contributor> list = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement("SELECT uuid, contribution FROM player_stats WHERE nation_id = ? ORDER BY contribution DESC LIMIT ?");
      ) {
         ps.setInt(1, nationId);
         ps.setInt(2, limit);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            list.add(new NationManager.Contributor(UUID.fromString(rs.getString("uuid")), rs.getDouble("contribution")));
         }
      } catch (SQLException var12) {
         this.plugin.getLogger().warning("NationManager: " + var12.getMessage());
      }

      return list;
   }

   public boolean createNation(Player l, String name, Location loc) {
      if (this.getNationByLeader(l.getUniqueId()) != null) {
         l.sendMessage(Component.text("あなたは既に国家のリーダーです。先に国家を解散してください。", NamedTextColor.RED));
         return false;
      } else if (this.getPlayerNationId(l.getUniqueId()) != -1) {
         l.sendMessage(Component.text("あなたは既に国家に所属しています。先に /nation leave で脱退してください。", NamedTextColor.RED));
         return false;
      } else {
         String problem = this.checkFoundingSpot(loc);
         if (problem != null) {
            l.sendMessage(Component.text(problem, NamedTextColor.RED));
            return false;
         }

         try {
            boolean var9;
            try (
               Connection conn = this.plugin.getDatabaseManager().getConnection();
               PreparedStatement ps = conn.prepareStatement(
                  "INSERT INTO nations (name, leader_uuid, created_at, core_world, core_x, core_y, core_z, parent_nation_id, balance, debt, war_wins, cap_warn_since) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                  1
               );
            ) {
               ps.setString(1, name);
               ps.setString(2, l.getUniqueId().toString());
               ps.setString(3, LocalDateTime.now().toString());
               ps.setString(4, loc.getWorld().getName());
               ps.setInt(5, loc.getBlockX());
               ps.setInt(6, loc.getBlockY());
               ps.setInt(7, loc.getBlockZ());
               ps.setInt(8, -1);
               ps.setDouble(9, 0.0);
               ps.setDouble(10, 0.0);
               ps.setInt(11, 0);
               ps.setString(12, null);
               ps.executeUpdate();
               ResultSet rs = ps.getGeneratedKeys();
               if (!rs.next()) {
                  return false;
               }

               int id = rs.getInt(1);
               Nation n = new Nation(id, name, l.getUniqueId(), LocalDateTime.now(), 1, loc, -1, 0.0, 0.0, 0, null, null, null);
               this.cache.put(id, n);
               this.updateTerritory(n);
               this.joinNation(l, id);
               l.getInventory().addItem(new ItemStack[]{this.plugin.getGuiManager().getConfidentialFile(name)});
               l.sendMessage(Component.text("国家「" + name + "」を建国しました！機密情報ファイルを配布しました。", NamedTextColor.GREEN));
               var9 = true;
            }

            return var9;
         } catch (SQLException var14) {
            l.sendMessage(Component.text("その名前は既に使われています。", NamedTextColor.RED));
            return false;
         }
      }
   }

   public void joinNation(Player p, int id) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            "INSERT INTO player_stats (uuid, nation_id, contribution) VALUES (?, ?, 0) ON CONFLICT(uuid) DO UPDATE SET nation_id = ?, contribution = 0"
         );
      ) {
         ps.setString(1, p.getUniqueId().toString());
         ps.setInt(2, id);
         ps.setInt(3, id);
         ps.executeUpdate();
         this.playerNationCache.put(p.getUniqueId(), id);
         Nation nation = this.cache.get(id);
         String nationName = nation != null ? nation.getName() : "国家";
         p.sendMessage(Component.text("国家「" + nationName + "」に加入しました！", NamedTextColor.GREEN));
         Component msg = Component.text("[勧誘] " + p.getName() + " が我々の国家「" + nationName + "」に加入しました！", NamedTextColor.GREEN);

         for (Player member : Bukkit.getOnlinePlayers()) {
            if (this.isPlayerInNation(member, id) && !member.getUniqueId().equals(p.getUniqueId())) {
               member.sendMessage(msg);
            }
         }

         this.checkCapOnMemberChange(id);
         this.plugin.getLogManager().log(id, "JOIN", p.getName() + " が加入。");
      } catch (SQLException var14) {
         this.plugin.getLogger().warning("NationManager: " + var14.getMessage());
      }
   }

   /**
    * 属領を独立させる。実行できるのはその属領を支配している宗主国のリーダーだけ。
    * 実行者を受け取らないと、GUI経由でいくらでも他人の属領を解放できてしまう。
    */
   public void releaseColony(Player actor, int colonyId) {
      Nation colony = this.cache.get(colonyId);
      if (colony == null) {
         actor.sendMessage(Component.text("その国家は存在しません。", NamedTextColor.RED));
         return;
      }

      Nation parent = this.getNationByLeader(actor.getUniqueId());
      if (parent == null || colony.getParentNationId() != parent.getId()) {
         actor.sendMessage(Component.text("あなたはこの属領の宗主国のリーダーではありません。", NamedTextColor.RED));
         return;
      }

      this.releaseColony(colonyId);
   }

   public void releaseColony(int colonyId) {
      Nation colony = this.cache.get(colonyId);
      if (colony != null) {
         colony.setParentNationId(-1);
         colony.setColonizedAt(null);
         colony.setImmuneUntil(LocalDateTime.now().plusMinutes(this.plugin.getConfigManager().indepProtectionMinutes));
         this.saveNationEconomicData(colony);
         Bukkit.broadcast(Component.text("【属領解放】 ", NamedTextColor.GOLD).append(Component.text(colony.getName() + " は独立を認められました。", NamedTextColor.WHITE)));
      }
   }

   public void addWarWin(int id) {
      Nation n = this.cache.get(id);
      if (n != null) {
         n.setWarWins(n.getWarWins() + 1);

         try (
            Connection conn = this.plugin.getDatabaseManager().getConnection();
            PreparedStatement ps = conn.prepareStatement("UPDATE nations SET war_wins = war_wins + 1 WHERE id = ?");
         ) {
            ps.setInt(1, id);
            ps.executeUpdate();
         } catch (SQLException var11) {
            this.plugin.getLogger().warning("NationManager: " + var11.getMessage());
         }
      }
   }

   public void sendCitizenInvite(Player leader, Player target) {
      Nation n = this.getNationByLeader(leader.getUniqueId());
      if (n != null) {
         this.citizenInvites.put(target.getUniqueId(), n.getId());
         target.sendMessage(Component.text("════════════════════════════════════", NamedTextColor.DARK_GRAY));
         target.sendMessage(Component.text(n.getName() + " から勧誘されました！", NamedTextColor.GOLD));
         target.sendMessage(Component.text("チャットで 「はい」 または 「いいえ」 と打ってください。", NamedTextColor.WHITE));
         target.sendMessage(Component.text("════════════════════════════════════", NamedTextColor.DARK_GRAY));
         leader.sendMessage(Component.text(target.getName() + " を勧誘しました。", NamedTextColor.GREEN));
      }
   }

   public void handleInviteResponse(Player target, boolean accept) {
      Integer nid = this.citizenInvites.remove(target.getUniqueId());
      if (nid != null && accept) {
         this.joinNation(target, nid);
      }
   }

   public boolean hasPendingInvite(UUID uuid) {
      return this.citizenInvites.containsKey(uuid);
   }

   /**
    * 金額として受け付けてよい値か。
    * {@code Double.parseDouble} は "NaN" を通してしまい、NaN は {@code <=} や {@code <} の
    * 比較がすべて false になるため、これを入れないと全ての残高チェックをすり抜ける。
    */
   public static boolean isValidAmount(double a) {
      return Double.isFinite(a) && a > 0.0;
   }

   public void depositToTreasury(Player p, int id, double a) {
      if (!isValidAmount(a)) {
         p.sendMessage(Component.text("無効な金額です。", NamedTextColor.RED));
      } else if (!(EconomyHook.getEconomy().getBalance(p) < a)) {
         Nation n = this.cache.get(id);
         if (n != null) {
            EconomyHook.getEconomy().withdrawPlayer(p, a);
            n.setBalance(n.getBalance() + a);
            this.saveNationEconomicData(n);

            try (
               Connection conn = this.plugin.getDatabaseManager().getConnection();
               PreparedStatement ps = conn.prepareStatement("UPDATE player_stats SET contribution = contribution + ? WHERE uuid = ?");
            ) {
               ps.setDouble(1, a * this.plugin.getConfigManager().contributionRatio);
               ps.setString(2, p.getUniqueId().toString());
               ps.executeUpdate();
            } catch (SQLException var14) {
               this.plugin.getLogger().warning("NationManager: " + var14.getMessage());
            }

            p.sendMessage(Component.text("国庫に " + a + "円 寄付しました。", NamedTextColor.GREEN));
         }
      } else {
         p.sendMessage(Component.text("所持金不足", NamedTextColor.RED));
      }
   }

   public void withdrawFromTreasury(Player p, int id, double a) {
      Nation n = this.cache.get(id);
      if (n != null) {
         if (!n.getLeaderUUID().equals(p.getUniqueId())) {
            p.sendMessage(Component.text("国庫からの引き出しは国家代表のみ可能です。", NamedTextColor.RED));
         } else if (!isValidAmount(a)) {
            p.sendMessage(Component.text("無効な金額です。", NamedTextColor.RED));
         } else if (n.getBalance() < a) {
            p.sendMessage(Component.text("国庫の残高が不足しています。(現在国庫残高: " + String.format("%,.0f", n.getBalance()) + "円)", NamedTextColor.RED));
         } else {
            n.setBalance(n.getBalance() - a);
            this.saveNationEconomicData(n);
            EconomyHook.getEconomy().depositPlayer(p, a);
            p.sendMessage(Component.text("国庫から " + String.format("%,.0f", a) + "円 引き出しました。", NamedTextColor.GREEN));
            this.plugin.getLogManager().log(id, "ECON", p.getName() + " が国庫から " + String.format("%,.0f", a) + "円 引き出しました。");
         }
      }
   }

   public void repayNationDebt(Player p, int id, double a) {
      if (!isValidAmount(a)) {
         p.sendMessage(Component.text("無効な金額です。", NamedTextColor.RED));
         return;
      }

      Nation n = this.cache.get(id);
      if (n != null && !(n.getDebt() <= 0.0)) {
         double act = Math.min(a, n.getDebt());
         if (EconomyHook.getEconomy().getBalance(p) < act) {
            p.sendMessage(Component.text("所持金不足", NamedTextColor.RED));
         } else {
            EconomyHook.getEconomy().withdrawPlayer(p, act);
            n.setDebt(n.getDebt() - act);
            this.saveNationEconomicData(n);
            p.sendMessage(Component.text(act + "円 返済しました。", NamedTextColor.GREEN));
         }
      } else {
         p.sendMessage(Component.text("借金はありません。", NamedTextColor.RED));
      }
   }

   public void upgradeNation(Player l) {
      Nation n = this.getNationByLeader(l.getUniqueId());
      if (n != null && n.getParentNationId() == -1) {
         int next = n.getLevel() + 1;
         if (next > 10) {
            l.sendMessage(Component.text("既に最大レベルに達しています。", NamedTextColor.RED));
         } else {
            int members = this.getMemberCount(n.getId());
            int currentCap = 5 + Math.max(0, members - 1);
            if (currentCap > 10) {
               currentCap = 10;
            }

            if (next > currentCap) {
               l.sendMessage(Component.text("現在、国民数不足によりレベル上限が制限されています。国民を勧誘して上限を解放してください。(現在上限: Lv." + currentCap + ")", NamedTextColor.RED));
            } else {
               double cost = this.plugin.getConfigManager().getLevelUpCost(next);
               if (n.getBalance() < cost) {
                  l.sendMessage(Component.text("国庫資金不足！", NamedTextColor.RED));
               } else {
                  n.setBalance(n.getBalance() - cost);
                  n.setLevel(next);
                  this.saveNationEconomicData(n);

                  try (
                     Connection conn = this.plugin.getDatabaseManager().getConnection();
                     PreparedStatement ps = conn.prepareStatement("UPDATE nations SET level = ? WHERE id = ?");
                  ) {
                     ps.setInt(1, next);
                     ps.setInt(2, n.getId());
                     ps.executeUpdate();
                  } catch (SQLException var16) {
                     this.plugin.getLogger().warning("NationManager: " + var16.getMessage());
                  }

                  int skipped = this.updateTerritory(n);
                  l.sendMessage(Component.text("レベル Lv." + next + " にアップ！", NamedTextColor.GREEN));
                  if (skipped > 0) {
                     l.sendMessage(Component.text("※ " + skipped + " チャンクは他国の領土のため取得できませんでした。", NamedTextColor.YELLOW));
                  }
               }
            }
         }
      }
   }

   /**
    * 解散の確認を求める。実際に消すのはチャットで confirm と入力されたとき
    * （{@link com.example.nationsystem.listeners.ChatListener}）。
    * 解散できない条件はここで先に弾き、確認を取ってから断る、という流れにはしない。
    */
   public void requestDeleteNation(Player l) {
      Nation n = this.getNationByLeader(l.getUniqueId());
      if (n == null) {
         l.sendMessage(Component.text("あなたは国家のリーダーではありません。", NamedTextColor.RED));
      } else if (n.getDebt() > 0.0) {
         l.sendMessage(Component.text("借金が残っているため、完済するまで国家を解散できません。", NamedTextColor.RED));
      } else {
         this.pendingDisband.put(l.getUniqueId(), System.currentTimeMillis());
         int members = this.getMemberCount(n.getId());
         l.sendMessage(Component.text("━━━━━━━━━━━━━━━━━━━━", NamedTextColor.DARK_RED));
         l.sendMessage(Component.text("国家「" + n.getName() + "」を解散しようとしています。", NamedTextColor.RED, TextDecoration.BOLD));
         l.sendMessage(Component.text("領土 " + this.plugin.getTerritoryManager().getChunkCount(n.getId()) + " チャンクと国民 " + members + " 名の所属が失われます。", NamedTextColor.GRAY));
         l.sendMessage(Component.text("この操作は取り消せません。", NamedTextColor.GRAY));
         l.sendMessage(Component.text("本当に解散する場合は 60秒以内に ", NamedTextColor.YELLOW).append(Component.text("confirm", NamedTextColor.WHITE, TextDecoration.BOLD)).append(Component.text(" とチャットに入力してください。", NamedTextColor.YELLOW)));
         l.sendMessage(Component.text("それ以外を入力すると取り消されます。", NamedTextColor.GRAY));
         l.sendMessage(Component.text("━━━━━━━━━━━━━━━━━━━━", NamedTextColor.DARK_RED));
      }
   }

   public void deleteNation(Player l) {
      Nation n = this.getNationByLeader(l.getUniqueId());
      if (n != null) {
         if (n.getDebt() > 0.0) {
            l.sendMessage(Component.text("借金が残っているため、完済するまで国家を解散できません。", NamedTextColor.RED));
         } else {
            try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
               try (PreparedStatement ps = conn.prepareStatement("DELETE FROM nations WHERE id = ?")) {
                  ps.setInt(1, n.getId());
                  ps.executeUpdate();
               }

               List<UUID> formerMembers = this.getNationMembers(n.getId());

               try (PreparedStatement ps = conn.prepareStatement("UPDATE player_stats SET nation_id = -1, contribution = 0 WHERE nation_id = ?")) {
                  ps.setInt(1, n.getId());
                  ps.executeUpdate();
               }

               for (UUID member : formerMembers) {
                  this.playerNationCache.put(member, -1);
               }

               this.plugin.getTerritoryManager().removeTerritory(n.getId());
               this.cache.remove(n.getId());
               l.sendMessage(Component.text("国家を解散しました。", NamedTextColor.YELLOW));
            } catch (SQLException var13) {
               this.plugin.getLogger().warning("NationManager: " + var13.getMessage());
            }
         }
      }
   }

   public void saveNationEconomicData(Nation n) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            "UPDATE nations SET balance = ?, debt = ?, parent_nation_id = ?, colonized_at = ?, immune_until = ?, cap_warn_since = ? WHERE id = ?"
         );
      ) {
         ps.setDouble(1, n.getBalance());
         ps.setDouble(2, n.getDebt());
         ps.setInt(3, n.getParentNationId());
         ps.setString(4, n.getColonizedAt() != null ? n.getColonizedAt().toString() : null);
         ps.setString(5, n.getImmuneUntil() != null ? n.getImmuneUntil().toString() : null);
         ps.setString(6, n.getCapWarnSince() != null ? n.getCapWarnSince().toString() : null);
         ps.setInt(7, n.getId());
         ps.executeUpdate();
      } catch (SQLException var10) {
         this.plugin.getLogger().warning("NationManager: " + var10.getMessage());
      }
   }

   public void quitNation(Player p) {
      int nid = this.getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         Nation n = this.cache.get(nid);
         if (n == null || !n.getLeaderUUID().equals(p.getUniqueId())) {
            try (
               Connection conn = this.plugin.getDatabaseManager().getConnection();
               PreparedStatement ps = conn.prepareStatement("UPDATE player_stats SET nation_id = -1, contribution = 0 WHERE uuid = ?");
            ) {
               ps.setString(1, p.getUniqueId().toString());
               ps.executeUpdate();
               this.playerNationCache.put(p.getUniqueId(), -1);
               p.sendMessage(Component.text("脱退しました。", NamedTextColor.YELLOW));
               this.checkCapOnMemberChange(nid);
            } catch (SQLException var12) {
               this.plugin.getLogger().warning("NationManager: " + var12.getMessage());
            }
         }
      }
   }

   public void checkCapOnMemberChange(int nid) {
      Nation n = this.cache.get(nid);
      if (n != null) {
         int members = this.getMemberCount(nid);
         int currentCap = 5 + Math.max(0, members - 1);
         if (currentCap > 10) {
            currentCap = 10;
         }

         if (n.getLevel() > currentCap) {
            if (n.getCapWarnSince() == null) {
               n.setCapWarnSince(LocalDateTime.now());
               this.saveNationEconomicData(n);
               Player leader = Bukkit.getPlayer(n.getLeaderUUID());
               if (leader != null) {
                  leader.sendMessage(
                     Component.text(
                           "[警告] 国民数が減少し、レベル上限（Lv." + currentCap + "）を下回りました。24時間以内に国民を増やすかレベル要件を満たさない場合、領土が Lv." + currentCap + " の範囲に縮小されます！",
                           NamedTextColor.RED
                        )
                        .decorate(TextDecoration.BOLD)
                  );
               }
            }
         } else if (n.getCapWarnSince() != null) {
            n.setCapWarnSince(null);
            this.saveNationEconomicData(n);
            Player leader = Bukkit.getPlayer(n.getLeaderUUID());
            if (leader != null) {
               leader.sendMessage(Component.text("[情報] 国民数が戻ったため、領土縮小の警告は解除されました。", NamedTextColor.GREEN));
            }
         }
      }
   }

   public void startCapCheckTask() {
      Bukkit.getScheduler()
         .runTaskTimer(
            this.plugin,
            () -> {
               for (Nation n : this.cache.values()) {
                  int members = this.getMemberCount(n.getId());
                  int currentCap = 5 + Math.max(0, members - 1);
                  if (currentCap > 10) {
                     currentCap = 10;
                  }

                  if (n.getLevel() > currentCap) {
                     if (n.getCapWarnSince() == null) {
                        n.setCapWarnSince(LocalDateTime.now());
                        this.saveNationEconomicData(n);
                        Player leader = Bukkit.getPlayer(n.getLeaderUUID());
                        if (leader != null) {
                           leader.sendMessage(
                              Component.text(
                                    "[警告] 国民数が減少し、レベル上限（Lv." + currentCap + "）を下回りました。24時間以内に国民を増やすかレベル要件を満たさない場合、領土が Lv." + currentCap + " の範囲に縮小されます！",
                                    NamedTextColor.RED
                                 )
                                 .decorate(TextDecoration.BOLD)
                           );
                        }
                     } else if (LocalDateTime.now().isAfter(n.getCapWarnSince().plusHours(24L))) {
                        this.plugin.getTerritoryManager().removeTerritory(n.getId());
                        n.setLevel(currentCap);
                        n.setCapWarnSince(null);
                        this.saveNationEconomicData(n);
                        this.updateTerritory(n);
                        Bukkit.broadcast(
                           Component.text(
                              "【警告】 24時間が経過しましたが国民数が不足していたため、" + n.getName() + " のレベルが Lv." + currentCap + " に引き下げられ、領土が縮小されました。", NamedTextColor.RED
                           )
                        );
                     }
                  } else if (n.getCapWarnSince() != null) {
                     n.setCapWarnSince(null);
                     this.saveNationEconomicData(n);
                     Player leader = Bukkit.getPlayer(n.getLeaderUUID());
                     if (leader != null) {
                        leader.sendMessage(Component.text("[情報] 国民数が戻ったため、領土縮小の警告は解除されました。", NamedTextColor.GREEN));
                     }
                  }
               }
            },
            1200L,
            1200L
         );
   }

   public List<Nation> getColonies(int suzerainId) {
      List<Nation> col = new ArrayList<>();

      for (Nation n : this.cache.values()) {
         if (n.getParentNationId() == suzerainId) {
            col.add(n);
         }
      }

      return col;
   }

   public boolean canRequestIndependence(Nation n) {
      return n.getParentNationId() != -1 && n.getColonizedAt() != null
         ? LocalDateTime.now().isAfter(n.getColonizedAt().plusMinutes(this.plugin.getConfigManager().indepMinMinutes))
         : false;
   }

   /**
    * コアを中心にレベル相応の範囲を領有する。
    * 他国が既に持っているチャンクは奪わないので、実際に取れなかった数を返す。
    */
   public int updateTerritory(Nation n) {
      int r = this.plugin.getConfigManager().getLevelSize(n.getLevel());
      Chunk c = n.getCoreLocation().getChunk();
      int skipped = 0;

      for (int x = -r; x <= r; x++) {
         for (int z = -r; z <= r; z++) {
            if (!this.plugin.getTerritoryManager().claimChunk(n.getId(), c.getWorld().getChunkAt(c.getX() + x, c.getZ() + z))) {
               skipped++;
            }
         }
      }

      return skipped;
   }

   /**
    * そこに建国してよいか調べる。問題があれば理由の文言を返し、無ければ null。
    *
    * <p>以前はこの検査が無く、{@code claimChunk} が INSERT OR REPLACE だったため、
    * 他国の領土のど真ん中で建国するだけでチャンクを奪えた。
    */
   public String checkFoundingSpot(Location loc) {
      if (loc == null || loc.getWorld() == null) {
         return "建国する場所を特定できませんでした。";
      }

      int r = this.plugin.getConfigManager().getLevelSize(1);
      String world = loc.getWorld().getName();
      int cx = loc.getBlockX() >> 4;
      int cz = loc.getBlockZ() >> 4;

      for (int x = -r; x <= r; x++) {
         for (int z = -r; z <= r; z++) {
            Integer owner = this.plugin.getTerritoryManager().getNationAt(world, cx + x, cz + z);
            if (owner != null) {
               Nation o = this.cache.get(owner);
               return "この場所は既に国家「" + (o != null ? o.getName() : "不明") + "」の領土です。";
            }
         }
      }

      int min = this.plugin.getConfigManager().minDistanceChunks;
      for (Nation other : this.cache.values()) {
         Location core = other.getCoreLocation();
         if (core != null && core.getWorld() != null && core.getWorld().getName().equals(world)) {
            int dist = Math.max(Math.abs((core.getBlockX() >> 4) - cx), Math.abs((core.getBlockZ() >> 4) - cz));
            if (dist < min) {
               return "国家「" + other.getName() + "」に近すぎます。他国の中心から " + min + " チャンク以上離れてください。（現在 " + dist + " チャンク）";
            }
         }
      }

      return null;
   }

   public Nation getNation(int id) {
      return this.cache.get(id);
   }

   public Nation getNationByLeader(UUID u) {
      return this.cache.values().stream().filter(n -> n.getLeaderUUID().equals(u)).findFirst().orElse(null);
   }

   public Optional<Nation> getNationByName(String n) {
      return this.cache.values().stream().filter(x -> x.getName().equalsIgnoreCase(n)).findFirst();
   }

   public Collection<Nation> getAllNations() {
      return this.cache.values();
   }

   public record Contributor(UUID uuid, double score) {
   }
}
