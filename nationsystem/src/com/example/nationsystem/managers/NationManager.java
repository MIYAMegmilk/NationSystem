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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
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
   /**
    * コアブロックの位置（{@code "world,x,y,z"}） -> 国ID。
    * ブロックを壊すたび・右クリックするたびに引くので、全国家を舐めずに済むよう持っておく。
    */
   private final Map<String, Integer> coreBlocks = new ConcurrentHashMap<>();
   /**
    * コアがあるチャンク（{@code "world,cx,cz"}） -> 国ID。
    * チャンク読み込み時に「そこにコアを置き直す必要があるか」を定数時間で判定するため。
    * 建国位置は {@code min-distance-chunks} で離されているので、1チャンクに2つのコアは載らない。
    */
   private final Map<String, Integer> coresByChunk = new ConcurrentHashMap<>();
   /** nexus 設置モードに入っている代表 -> 開始時刻(ms)。次に置いたブロックの位置へコアを移す。 */
   public final Map<UUID, Long> awaitingNexusMove = new ConcurrentHashMap<>();
   /** nexus 設置モードの有効時間。放置したまま普通に建築されると事故になるので短くしてある。 */
   public static final long NEXUS_MODE_MILLIS = 60000L;

   public NationManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
      this.startCapCheckTask();
   }

   public void load() {
      this.cache.clear();
      this.playerNationCache.clear();
      this.coreBlocks.clear();
      this.coresByChunk.clear();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
         ResultSet rs = stmt.executeQuery(this.sql("SELECT * FROM {nations}"));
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
            this.indexCore(n);
         }
      } catch (SQLException e) {
         // ここで落ちると全国家がメモリに載らない。以後の操作が「国が存在しない」ように振る舞うので severe。
         this.plugin.getLogger().severe("国家データの読み込みに失敗しました。国家が存在しない状態で起動します: " + e.getMessage());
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
            PreparedStatement ps = conn.prepareStatement(this.sql("SELECT nation_id FROM {player_stats} WHERE uuid = ?"));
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
            PreparedStatement ps = conn.prepareStatement(this.sql("SELECT COUNT(*) FROM {player_stats} WHERE nation_id = ?"));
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
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT uuid FROM {player_stats} WHERE nation_id = ?"));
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
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT uuid, contribution FROM {player_stats} WHERE nation_id = ? ORDER BY contribution DESC LIMIT ?"));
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

         // 国家の行と、建国者を国民にする行はセットで入らないと意味がない。
         // 片方だけ通ると「自分が建てた国に所属していない代表」ができる。
         LocalDateTime now = LocalDateTime.now();
         int[] newId = {-1};

         boolean done = this.plugin.getDatabaseManager().inTransaction("国家「" + name + "」の建国", conn -> {
            try (
               PreparedStatement ps = conn.prepareStatement(
                  this.sql("INSERT INTO {nations} (name, leader_uuid, created_at, core_world, core_x, core_y, core_z, parent_nation_id, balance, debt, war_wins, cap_warn_since) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)"),
                  Statement.RETURN_GENERATED_KEYS
               );
            ) {
               ps.setString(1, name);
               ps.setString(2, l.getUniqueId().toString());
               ps.setString(3, now.toString());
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

               try (ResultSet rs = ps.getGeneratedKeys()) {
                  if (!rs.next()) {
                     throw new SQLException("採番された国家 ID を取得できませんでした。");
                  }

                  newId[0] = rs.getInt(1);
               }
            }

            this.setPlayerNation(conn, l.getUniqueId(), newId[0]);
         });

         if (!done) {
            // name が UNIQUE なので、実運用でここに来るのはほぼ名前の重複。
            l.sendMessage(Component.text("建国できませんでした。その名前は既に使われている可能性があります。", NamedTextColor.RED));
            return false;
         }

         int id = newId[0];
         Nation n = new Nation(id, name, l.getUniqueId(), now, 1, loc, -1, 0.0, 0.0, 0, null, null, null);
         this.cache.put(id, n);
         this.playerNationCache.put(l.getUniqueId(), id);
         this.indexCore(n);
         // 置こうとした場所なので元は空気。建国の意思表示があった位置なので上書きしてよい。
         this.ensureCoreBlock(n, true);
         this.updateTerritory(n);
         l.getInventory().addItem(new ItemStack[]{this.plugin.getGuiManager().getConfidentialFile(name)});
         l.sendMessage(Component.text("国家「" + name + "」を建国しました！機密情報ファイルを配布しました。", NamedTextColor.GREEN));
         l.sendMessage(
            Component.text("コアのあるチャンクを領有しました。（1 / " + this.getMaxChunks(n) + "）", NamedTextColor.AQUA)
         );
         l.sendMessage(
            Component.text("領土を広げるには、広げたいチャンクに立って /nation claim を実行してください。", NamedTextColor.GRAY)
         );
         l.sendMessage(
            Component.text("チャンクの区切りは F3+G で確認できます。", NamedTextColor.GRAY)
         );
         this.plugin.getLogManager().log(id, "JOIN", l.getName() + " が建国。");
         return true;
      }
   }

   /** プレイヤーの所属国を書き換える。呼び出し側のトランザクションに相乗りする。 */
   private void setPlayerNation(Connection conn, UUID uuid, int nationId) throws SQLException {
      try (
         PreparedStatement ps = conn.prepareStatement(
            this.sql("INSERT INTO {player_stats} (uuid, nation_id, contribution) VALUES (?, ?, 0) ON CONFLICT(uuid) DO UPDATE SET nation_id = ?, contribution = 0")
         );
      ) {
         ps.setString(1, uuid.toString());
         ps.setInt(2, nationId);
         ps.setInt(3, nationId);
         ps.executeUpdate();
      }
   }

   public void joinNation(Player p, int id) {
      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         this.setPlayerNation(conn, p.getUniqueId(), id);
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
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + id + " への加入処理に失敗しました (" + p.getName() + "): " + e.getMessage());
         p.sendMessage(Component.text("加入処理に失敗しました。管理者に連絡してください。", NamedTextColor.RED));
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
            PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET war_wins = war_wins + 1 WHERE id = ?"));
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
               PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET contribution = contribution + ? WHERE uuid = ?"));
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
                     PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET level = ? WHERE id = ?"));
                  ) {
                     ps.setInt(1, next);
                     ps.setInt(2, n.getId());
                     ps.executeUpdate();
                  } catch (SQLException var16) {
                     this.plugin.getLogger().warning("NationManager: " + var16.getMessage());
                  }

                  // レベルアップで領土は広がらない。上限が増えるだけで、実際に取るのは /nation claim。
                  int max = this.getMaxChunks(n);
                  int owned = this.plugin.getTerritoryManager().getChunkCount(n.getId());
                  l.sendMessage(Component.text("レベル Lv." + next + " にアップ！", NamedTextColor.GREEN));
                  l.sendMessage(
                     Component.text("領有できるチャンクの上限が " + max + " になりました。（現在 " + owned + " / " + max + "）", NamedTextColor.AQUA)
                  );
                  l.sendMessage(Component.text("領土を広げるには、広げたいチャンクに立って /nation claim を実行してください。", NamedTextColor.GRAY));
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
            // 解散は3つのテーブルにまたがる。素で流すと途中で落ちたときに
            // 「国は消えたが国民の所属と領土は残っている」状態ができるので、まとめて取り消せるようにする。
            List<UUID> formerMembers = this.getNationMembers(n.getId());
            boolean done = this.plugin.getDatabaseManager().inTransaction("国家 " + n.getId() + " の解散", conn -> {
               try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {nations} WHERE id = ?"))) {
                  ps.setInt(1, n.getId());
                  ps.executeUpdate();
               }

               try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET nation_id = -1, contribution = 0 WHERE nation_id = ?"))) {
                  ps.setInt(1, n.getId());
                  ps.executeUpdate();
               }

               this.plugin.getTerritoryManager().deleteTerritoryOf(conn, n.getId());
            });

            if (!done) {
               l.sendMessage(Component.text("国家の解散に失敗しました。時間をおいて試すか、管理者に連絡してください。", NamedTextColor.RED));
               return;
            }

            // コミットが通ってからメモリを合わせる。先に消すと、失敗したときに DB と食い違う。
            for (UUID member : formerMembers) {
               this.playerNationCache.put(member, -1);
            }

            this.plugin.getTerritoryManager().forgetTerritoryOf(n.getId());
            this.removeCoreBlock(n);
            this.unindexCore(n);
            this.cache.remove(n.getId());
            l.sendMessage(Component.text("国家を解散しました。", NamedTextColor.YELLOW));
         }
      }
   }

   /**
    * 国家の可変データを書き戻す。
    *
    * <p><b>{@code level} を含めているのは意図的。</b>以前はこの UPDATE に level が無く、
    * 国民数不足による強制降格（{@code startCapCheckTask}）が永続化されないため、
    * 再起動するとレベルだけ元に戻り、起動のたびに再警告 → 再降格を繰り返していた。
    * キャッシュ側の値が常に正なので、ここでまとめて書く。
    */
   public void saveNationEconomicData(Nation n) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("UPDATE {nations} SET level = ?, balance = ?, debt = ?, parent_nation_id = ?, colonized_at = ?, immune_until = ?, cap_warn_since = ? WHERE id = ?")
         );
      ) {
         ps.setInt(1, n.getLevel());
         ps.setDouble(2, n.getBalance());
         ps.setDouble(3, n.getDebt());
         ps.setInt(4, n.getParentNationId());
         ps.setString(5, n.getColonizedAt() != null ? n.getColonizedAt().toString() : null);
         ps.setString(6, n.getImmuneUntil() != null ? n.getImmuneUntil().toString() : null);
         ps.setString(7, n.getCapWarnSince() != null ? n.getCapWarnSince().toString() : null);
         ps.setInt(8, n.getId());
         ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + n.getId() + " のデータ保存に失敗しました: " + e.getMessage());
      }
   }

   public void quitNation(Player p) {
      int nid = this.getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         Nation n = this.cache.get(nid);
         if (n == null || !n.getLeaderUUID().equals(p.getUniqueId())) {
            try (
               Connection conn = this.plugin.getDatabaseManager().getConnection();
               PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET nation_id = -1, contribution = 0 WHERE uuid = ?"));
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
                        // 降格しても領土は取り上げない。
                        // 以前はここで removeTerritory + updateTerritory をしていたが、
                        // 領土が手動 claim になった今それをやると、自分で選んで取った土地が
                        // 全部消えてコア中心の正方形に置き換わってしまう。
                        // 上限を超えている間は claim ができなくなるだけにする。
                        n.setLevel(currentCap);
                        n.setCapWarnSince(null);
                        this.saveNationEconomicData(n);

                        int max = this.getMaxChunks(n);
                        int owned = this.plugin.getTerritoryManager().getChunkCount(n.getId());
                        Bukkit.broadcast(
                           Component.text(
                              "【警告】 24時間が経過しましたが国民数が不足していたため、" + n.getName() + " のレベルが Lv." + currentCap + " に引き下げられました。", NamedTextColor.RED
                           )
                        );

                        Player leader = Bukkit.getPlayer(n.getLeaderUUID());
                        if (leader != null && owned > max) {
                           leader.sendMessage(
                              Component.text(
                                 "領土（" + owned + " チャンク）が新しい上限 " + max + " を超えています。上限を下回るまで /nation claim はできません。",
                                 NamedTextColor.YELLOW
                              )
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

   // ------------------------------------------------------------------
   // コアブロック
   //
   // 建国用ビーコンは以前「設置をキャンセルして座標だけ覚え、アイテムは消す」扱いだったので、
   // 建国後は世界のどこにも痕跡が残らなかった。いまは建国が確定した時点で
   // コア座標に本物のブロックを置き、そこを国の拠点兼、管理メニューの入口として使う。
   // ------------------------------------------------------------------

   private static String blockKey(String world, int x, int y, int z) {
      return world + "," + x + "," + y + "," + z;
   }

   private static String chunkKeyOf(String world, int x, int z) {
      return world + "," + (x >> 4) + "," + (z >> 4);
   }

   /** コアの位置を索引に載せる。ワールドが解決できない国は載せない。 */
   private void indexCore(Nation n) {
      Location core = n.getCoreLocation();
      if (core == null || core.getWorld() == null) {
         return;
      }

      String world = core.getWorld().getName();
      this.coreBlocks.put(blockKey(world, core.getBlockX(), core.getBlockY(), core.getBlockZ()), n.getId());
      this.coresByChunk.put(chunkKeyOf(world, core.getBlockX(), core.getBlockZ()), n.getId());
   }

   private void unindexCore(Nation n) {
      Location core = n.getCoreLocation();
      if (core == null || core.getWorld() == null) {
         return;
      }

      String world = core.getWorld().getName();
      this.coreBlocks.remove(blockKey(world, core.getBlockX(), core.getBlockY(), core.getBlockZ()));
      this.coresByChunk.remove(chunkKeyOf(world, core.getBlockX(), core.getBlockZ()));
   }

   /** その位置がどこかの国のコアなら国ID、そうでなければ null。 */
   public Integer getNationAtCore(Location loc) {
      if (loc == null || loc.getWorld() == null) {
         return null;
      }

      return this.coreBlocks.get(blockKey(loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()));
    }

   /** そのチャンクにコアを持つ国ID。無ければ null。 */
   public Integer getNationWithCoreInChunk(String world, int chunkX, int chunkZ) {
      return this.coresByChunk.get(world + "," + chunkX + "," + chunkZ);
   }

   /**
    * コア座標にコアブロックを置く。
    *
    * <p>チャンクが読み込まれていなければ何もしない（ここで読み込むと、起動時に国の数だけ
    * チャンクを展開することになる）。未読込ぶんは {@code CoreBlockListener} が
    * チャンク読み込み時に拾う。
    *
    * @param force true なら既存のブロックを上書きする。false なら置換可能なブロックのときだけ置く
    */
   public void ensureCoreBlock(Nation n, boolean force) {
      Location core = n != null ? n.getCoreLocation() : null;
      if (core == null || core.getWorld() == null) {
         return;
      }

      if (!core.getWorld().isChunkLoaded(core.getBlockX() >> 4, core.getBlockZ() >> 4)) {
         return;
      }

      Material want = this.plugin.getConfigManager().coreBlockType;
      Block block = core.getBlock();
      if (block.getType() == want) {
         return;
      }

      if (!force && !block.getType().isAir() && !block.isReplaceable()) {
         // プレイヤーが後から何かを建てている。黙って壊すと取り返しがつかないので触らない。
         this.plugin.getLogger()
            .warning(
               "国家「" + n.getName() + "」のコア位置 (" + core.getBlockX() + ", " + core.getBlockY() + ", " + core.getBlockZ()
                  + ") に " + block.getType() + " があるため、コアブロックを設置しませんでした。"
            );
         return;
      }

      block.setType(want, false);
   }

   /**
    * 読み込み済みチャンクにある全国家のコアブロックを補う。
    *
    * <p>起動時に1回だけ呼ぶ。未読込ぶんは {@code CoreBlockListener} の
    * {@code ChunkLoadEvent} が拾うので、ここでチャンクを読み込ませない。
    */
   public void placeMissingCoreBlocks() {
      int placed = 0;

      for (Nation n : this.cache.values()) {
         Location core = n.getCoreLocation();
         if (core == null || core.getWorld() == null) {
            continue;
         }

         if (!core.getWorld().isChunkLoaded(core.getBlockX() >> 4, core.getBlockZ() >> 4)) {
            continue;
         }

         if (core.getBlock().getType() != this.plugin.getConfigManager().coreBlockType) {
            this.ensureCoreBlock(n, false);
            placed++;
         }
      }

      if (placed > 0) {
         this.plugin.getLogger().info("読み込み済みチャンクにある " + placed + " 個の国家コアを確認・設置しました。");
      }
   }

   /**
    * nexus 設置モードに入る。次に置いたブロックの位置がコアになる。
    *
    * @return 入れなかった理由の文言。成功したら null
    */
   public String startNexusMove(Player p) {
      Nation n = this.getNationByLeader(p.getUniqueId());
      if (n == null) {
         return "コアを移設できるのは国家の代表だけです。";
      }

      if (this.plugin.getWarManager().getWarAsMember(n.getId()) != null) {
         // コア破壊が勝敗条件なので、戦争中に逃がせると戦争が成立しない。
         return "交戦中はコアを移設できません。";
      }

      double cost = this.plugin.getConfigManager().nexusMoveCost;
      if (n.getBalance() < cost) {
         return "国庫が不足しています。移設には " + String.format("%,.0f", cost) + "円 が必要です。（現在 "
            + String.format("%,.0f", n.getBalance()) + "円）";
      }

      this.awaitingNexusMove.put(p.getUniqueId(), System.currentTimeMillis());
      p.sendMessage(Component.text("[nexus] 設置モードに入りました。", NamedTextColor.AQUA).decorate(TextDecoration.BOLD));
      p.sendMessage(
         Component.text("次に自国の領土内に置いたブロックの位置へコアを移します。（" + NEXUS_MODE_MILLIS / 1000L + "秒以内）", NamedTextColor.GRAY)
      );

      if (cost > 0.0) {
         p.sendMessage(Component.text("移設費用: " + String.format("%,.0f", cost) + "円（国庫から引かれます）", NamedTextColor.GRAY));
      }

      p.sendMessage(Component.text("やめる場合はもう一度 /nation nexus を実行してください。", NamedTextColor.GRAY));
      return null;
   }

   /** nexus 設置モードを抜ける。 */
   public void cancelNexusMove(Player p) {
      this.awaitingNexusMove.remove(p.getUniqueId());
      p.sendMessage(Component.text("[nexus] 設置モードを解除しました。", NamedTextColor.YELLOW));
   }

   public boolean isAwaitingNexusMove(Player p) {
      Long since = this.awaitingNexusMove.get(p.getUniqueId());
      if (since == null) {
         return false;
      }

      if (System.currentTimeMillis() - since > NEXUS_MODE_MILLIS) {
         this.awaitingNexusMove.remove(p.getUniqueId());
         p.sendMessage(Component.text("[nexus] 時間切れのため設置モードを解除しました。", NamedTextColor.YELLOW));
         return false;
      }

      return true;
   }

   /**
    * コアを指定位置へ移す。
    *
    * <p>移設先は<b>自国の領土内に限る</b>。領土外へ出すと、コアを起点にしている
    * unclaim の分断判定と claim の隣接判定が成り立たなくなる。
    *
    * @return 失敗した理由の文言。成功したら null
    */
   public String moveNexusTo(Player p, Location target) {
      Nation n = this.getNationByLeader(p.getUniqueId());
      if (n == null) {
         return "コアを移設できるのは国家の代表だけです。";
      }

      if (this.plugin.getWarManager().getWarAsMember(n.getId()) != null) {
         return "交戦中はコアを移設できません。";
      }

      if (target == null || target.getWorld() == null) {
         return "移設先を特定できませんでした。";
      }

      String world = target.getWorld().getName();
      int cx = target.getBlockX() >> 4;
      int cz = target.getBlockZ() >> 4;

      Integer owner = this.plugin.getTerritoryManager().getNationAt(world, cx, cz);
      if (owner == null || owner != n.getId()) {
         return "コアは自国の領土内にしか置けません。先に /nation claim でそのチャンクを領有してください。";
      }

      Location old = n.getCoreLocation();
      if (old != null && old.getWorld() != null
         && old.getWorld().getName().equals(world)
         && old.getBlockX() == target.getBlockX()
         && old.getBlockY() == target.getBlockY()
         && old.getBlockZ() == target.getBlockZ()) {
         return "そこは既にコアの位置です。";
      }

      double cost = this.plugin.getConfigManager().nexusMoveCost;
      if (n.getBalance() < cost) {
         return "国庫が不足しています。移設には " + String.format("%,.0f", cost) + "円 が必要です。";
      }

      Location dest = new Location(target.getWorld(), target.getBlockX(), target.getBlockY(), target.getBlockZ());

      // 先に DB を書く。ここが失敗したら位置は動かさない（再起動で巻き戻るほうが厄介）。
      if (!this.saveNationCore(n, dest)) {
         return "コアの移設を保存できませんでした。時間をおいて試してください。";
      }

      // 旧コアを片付けてから索引を張り替える。
      this.removeCoreBlock(n);
      this.unindexCore(n);
      n.setCoreLocation(dest);
      this.indexCore(n);
      this.ensureCoreBlock(n, true);

      if (cost > 0.0) {
         n.setBalance(n.getBalance() - cost);
         this.saveNationEconomicData(n);
      }

      p.sendMessage(
         Component.text(
            "[nexus] コアを (" + dest.getBlockX() + ", " + dest.getBlockY() + ", " + dest.getBlockZ() + ") へ移設しました。",
            NamedTextColor.GREEN
         )
      );

      if (cost > 0.0) {
         p.sendMessage(Component.text("国庫から " + String.format("%,.0f", cost) + "円 を支払いました。", NamedTextColor.GRAY));
      }

      this.plugin.getLogManager().log(n.getId(), "ECON", p.getName() + " がコアを移設（-" + String.format("%,.0f", cost) + "円）。");
      return null;
   }

   /** コア座標だけを書き戻す。 */
   private boolean saveNationCore(Nation n, Location dest) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET core_world = ?, core_x = ?, core_y = ?, core_z = ? WHERE id = ?"));
      ) {
         ps.setString(1, dest.getWorld().getName());
         ps.setInt(2, dest.getBlockX());
         ps.setInt(3, dest.getBlockY());
         ps.setInt(4, dest.getBlockZ());
         ps.setInt(5, n.getId());
         ps.executeUpdate();
         return true;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + n.getId() + " のコア位置の保存に失敗しました: " + e.getMessage());
         return false;
      }
   }

   /** コアブロックを撤去する。国の解散時に呼ぶ。 */
   public void removeCoreBlock(Nation n) {
      Location core = n != null ? n.getCoreLocation() : null;
      if (core == null || core.getWorld() == null) {
         return;
      }

      if (!core.getWorld().isChunkLoaded(core.getBlockX() >> 4, core.getBlockZ() >> 4)) {
         // 読み込まれていないチャンクは触らない。索引からは外すので、以後コアとしては扱われない。
         return;
      }

      Block block = core.getBlock();
      if (block.getType() == this.plugin.getConfigManager().coreBlockType) {
         block.setType(Material.AIR, false);
      }
   }

   /**
    * その国が領有できるチャンク数の上限。
    *
    * <p>config の {@code levels.<lv>.max-chunks} で決まる。省略時は従来の
    * 「コア中心・半径 {@code size} の正方形」と同じ総数（Lv1 = 9 … Lv10 = 441）。
    */
   public int getMaxChunks(Nation n) {
      return this.plugin.getConfigManager().getLevelMaxChunks(n.getLevel());
   }

   /**
    * プレイヤーが今立っているチャンクを領有する。
    *
    * @return 失敗した理由の文言。成功したら null
    */
   public String claimHere(Player p) {
      Nation n = this.getNationByLeader(p.getUniqueId());
      if (n == null) {
         return "領土を広げられるのは国家の代表だけです。";
      }

      Chunk c = p.getLocation().getChunk();
      String world = c.getWorld().getName();
      TerritoryManager territory = this.plugin.getTerritoryManager();

      Integer owner = territory.getNationAt(world, c.getX(), c.getZ());
      if (owner != null) {
         if (owner == n.getId()) {
            return "このチャンクは既に自国の領土です。";
         }

         Nation other = this.cache.get(owner);
         return "このチャンクは国家「" + (other != null ? other.getName() : "不明") + "」の領土です。";
      }

      Location core = n.getCoreLocation();
      if (core == null || core.getWorld() == null) {
         return "国家のコアの位置を特定できないため、領土を広げられません。";
      }

      if (!core.getWorld().getName().equals(world)) {
         return "コアのあるワールド（" + core.getWorld().getName() + "）でのみ領土を広げられます。";
      }

      int max = this.getMaxChunks(n);
      int owned = territory.getChunkCount(n.getId());
      if (owned >= max) {
         return "領土が上限に達しています。（" + owned + " / " + max + "）レベルを上げるか、不要なチャンクを /nation unclaim してください。";
      }

      // 領土をまったく持たない国は、隣接を要求すると永久に claim できなくなる。
      // その場合に限りコアのあるチャンクを起点として認める。
      boolean bootstrap = owned == 0
         && (core.getBlockX() >> 4) == c.getX()
         && (core.getBlockZ() >> 4) == c.getZ();

      if (!bootstrap && !territory.isAdjacentToNation(n.getId(), world, c.getX(), c.getZ())) {
         if (owned == 0) {
            return "自国の領土がありません。まずコアのあるチャンクで /nation claim を実行してください。";
         }

         return "自国の領土と辺で接しているチャンクしか取得できません。（斜めは接触とみなしません）";
      }

      if (!territory.claimChunk(n.getId(), world, c.getX(), c.getZ())) {
         return "このチャンクは取得できませんでした。";
      }

      p.sendMessage(
         Component.text("チャンク (" + c.getX() + ", " + c.getZ() + ") を領有しました。（" + (owned + 1) + " / " + max + "）", NamedTextColor.GREEN)
      );
      return null;
   }

   /**
    * プレイヤーが今立っているチャンクの領有を手放す。
    *
    * <p>コアのあるチャンクは手放せない。また、手放すと領土が分断される場合も拒否する
    * （claim 側で隣接を必須にしているので、分断を許すと飛び地から好きな方向へ伸ばせてしまう）。
    *
    * @return 失敗した理由の文言。成功したら null
    */
   public String unclaimHere(Player p) {
      Nation n = this.getNationByLeader(p.getUniqueId());
      if (n == null) {
         return "領土を手放せるのは国家の代表だけです。";
      }

      Chunk c = p.getLocation().getChunk();
      String world = c.getWorld().getName();
      TerritoryManager territory = this.plugin.getTerritoryManager();

      Integer owner = territory.getNationAt(world, c.getX(), c.getZ());
      if (owner == null || owner != n.getId()) {
         return "ここは自国の領土ではありません。";
      }

      Location core = n.getCoreLocation();
      if (core == null || core.getWorld() == null) {
         return "国家のコアの位置を特定できないため、領土を手放せません。";
      }

      int coreX = core.getBlockX() >> 4;
      int coreZ = core.getBlockZ() >> 4;
      if (core.getWorld().getName().equals(world) && coreX == c.getX() && coreZ == c.getZ()) {
         return "コアがあるチャンクは手放せません。";
      }

      String key = world + "," + c.getX() + "," + c.getZ();

      // 手放す前後で「コアから辿り着ける領土」を比べる。
      // 減るのが手放すチャンク1つだけなら分断していない。
      // 元から飛び地になっているチャンクは両方の集合に入らないので、この比較には影響しない。
      Set<String> before = territory.collectConnected(n.getId(), core.getWorld().getName(), coreX, coreZ, null);
      if (before.contains(key)) {
         Set<String> after = territory.collectConnected(n.getId(), core.getWorld().getName(), coreX, coreZ, key);
         if (after.size() != before.size() - 1) {
            return "このチャンクを手放すと領土が分断されます。端のチャンクから手放してください。";
         }
      }

      if (!territory.unclaimChunk(n.getId(), world, c.getX(), c.getZ())) {
         return "ここは自国の領土ではありません。";
      }

      int owned = territory.getChunkCount(n.getId());
      p.sendMessage(
         Component.text(
            "チャンク (" + c.getX() + ", " + c.getZ() + ") を手放しました。（" + owned + " / " + this.getMaxChunks(n) + "）", NamedTextColor.YELLOW
         )
      );
      return null;
   }

   /**
    * コアを中心にレベル相応の範囲を領有する。
    *
    * <p><b>与えるのはコアが乗っている1チャンクだけ。</b>
    * 以前はここでコア中心の 3×3 をまとめて取っていたが、それだと建国した瞬間に
    * Lv1 の上限（9チャンク）を使い切ってしまい、{@code /nation claim} で
    * 1チャンクずつ広げる余地が無かった。
    *
    * <p>チャンクの区切りはマインクラフト本来のもの（{@code blockX >> 4}）。
    * ビーコンを置いた位置を中心にするのではなく、その位置が属するチャンクを取る。
    *
    * @return 取れなかったチャンク数（他国の領土だった場合）。成功なら 0
    */
   public int updateTerritory(Nation n) {
      Location core = n.getCoreLocation();
      if (core == null || core.getWorld() == null) {
         // ワールドを削除・リネームすると core_world が解決できず null になる。
         this.plugin.getLogger().warning("国家 " + n.getId() + " のコアのワールドが見つからないため、初期領土を設定できませんでした。");
         return 0;
      }

      String world = core.getWorld().getName();
      int cx = core.getBlockX() >> 4;
      int cz = core.getBlockZ() >> 4;
      return this.plugin.getTerritoryManager().claimChunk(n.getId(), world, cx, cz) ? 0 : 1;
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

   /** SQL を接続先の方言へ直す。テーブル名は <code>{nations}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
