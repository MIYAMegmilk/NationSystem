package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.RolePermission;
import com.example.nationsystem.models.War;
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
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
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
    * 更新経路は建国・加入（joinNation）・脱退や除名（detachMember）・解散（disbandInternal）だけなので、そこで必ず入れ替える。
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
   /**
    * {@code /nation home} の詠唱1件。
    * 開始時刻をそのまま識別子（世代）に使う。切断→再ログインで詠唱をやり直したとき、
    * 古い回の判定が後からテレポートを実行してしまうのを防ぐため。
    */
   public record HomeWarmup(long startedAt, Location origin) {
   }

   /** 詠唱中のプレイヤー -> その詠唱。永続化しないので、停止をまたいだテレポートは起きない。 */
   public final Map<UUID, HomeWarmup> homeWarmups = new ConcurrentHashMap<>();
   /** 詠唱の監視間隔（tick）。/hub /main /sigen と同じ 5 tick ごとに見る。 */
   private static final long HOME_WARMUP_STEP_TICKS = 5L;
   /** 監視1回あたりの想定経過時間(ms)。残り秒の表示が変わったかの判定にだけ使う。 */
   private static final long HOME_WARMUP_STEP_MILLIS = HOME_WARMUP_STEP_TICKS * 50L;
   /** これ以上動いたら詠唱をキャンセルする距離（ブロック）。視点を動かすだけなら許容する。 */
   private static final double HOME_WARMUP_TOLERANCE = 0.5;
   /** 国名として使える最大文字数。DB は utf8mb4 で 191 まで入るが、チャットと GUI の見た目でここまでに切る。 */
   private static final int NAME_MAX_LENGTH = 16;
   /** 他サーバーの改名・建国を取り込む間隔（tick）。20 tick = 1秒なので 1200 tick = 60秒。 */
   private static final long NAME_SYNC_PERIOD_TICKS = 1200L;
   /** 1周期で読み直す「知らない国」の上限。取りこぼしても次の周期で拾えるので急がない。 */
   private static final int NAME_SYNC_MAX_NEW_PER_PASS = 5;

   public NationManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
      this.startCapCheckTask();
      this.startNameSyncTask();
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
            Nation n = this.readNation(rs);
            this.cache.put(n.getId(), n);
            this.indexCore(n);
         }
      } catch (SQLException e) {
         // ここで落ちると全国家がメモリに載らない。以後の操作が「国が存在しない」ように振る舞うので severe。
         this.plugin.getLogger().severe("国家データの読み込みに失敗しました。国家が存在しない状態で起動します: " + e.getMessage());
      }
   }

   /** {@code {nations}} の1行を {@link Nation} に組み立てる。{@link #load()} と {@link #reloadNation(int)} で共通。 */
   private Nation readNation(ResultSet rs) throws SQLException {
      Location loc = new Location(Bukkit.getWorld(rs.getString("core_world")), rs.getInt("core_x"), rs.getInt("core_y"), rs.getInt("core_z"));
      Nation nation = new Nation(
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
      // コンストラクタの引数が既に13個あるので、改名日時は setter で入れる（1.6.4 で追加した列）
      nation.setRenamedAt(rs.getString("renamed_at") != null ? LocalDateTime.parse(rs.getString("renamed_at")) : null);
      return nation;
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

   /**
    * プレイヤーの所属国を書き換える。呼び出し側のトランザクションに相乗りする。ロールは持ち越さない（加入時は無役）。
    * joined_at は帰化猶予（CasusBelliManager）の判定用で、INSERT 側と UPDATE 側の両方に入れる。
    * 片方だけだと既存行（再加入）の加入日時が更新されず、猶予が一度も効かない。
    */
   private void setPlayerNation(Connection conn, UUID uuid, int nationId) throws SQLException {
      try (
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "INSERT INTO {player_stats} (uuid, nation_id, contribution, role_id, joined_at) VALUES (?, ?, 0, -1, ?) ON CONFLICT(uuid) DO UPDATE SET nation_id = ?, contribution = 0, role_id = -1, joined_at = ?"
            )
         );
      ) {
         String now = LocalDateTime.now().toString();
         ps.setString(1, uuid.toString());
         ps.setInt(2, nationId);
         ps.setString(3, now);
         ps.setInt(4, nationId);
         ps.setString(5, now);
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
         this.saveNationState(colony);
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

   public void sendCitizenInvite(Player inviter, Player target) {
      int nid = this.getPlayerNationId(inviter.getUniqueId());
      Nation n = this.getNation(nid);
      if (n == null) {
         inviter.sendMessage(Component.text("国家に所属していません。", NamedTextColor.RED));
         return;
      }

      // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
      if (!this.plugin.getRoleManager().hasPermissionFresh(inviter.getUniqueId(), nid, RolePermission.INVITE)) {
         inviter.sendMessage(Component.text("国民の勧誘権限がありません。", NamedTextColor.RED));
         return;
      }

      this.citizenInvites.put(target.getUniqueId(), n.getId());
      target.sendMessage(Component.text("════════════════════════════════════", NamedTextColor.DARK_GRAY));
      target.sendMessage(Component.text(n.getName() + " から勧誘されました！", NamedTextColor.GOLD));
      target.sendMessage(Component.text("チャットで 「はい」 または 「いいえ」 と打ってください。", NamedTextColor.WHITE));
      target.sendMessage(Component.text("════════════════════════════════════", NamedTextColor.DARK_GRAY));
      inviter.sendMessage(Component.text(target.getName() + " を勧誘しました。", NamedTextColor.GREEN));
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
            // 相対 SQL で足す。全列 UPDATE だと、古いキャッシュを持つ別サーバーの書き込みが
            // 他サーバーの入出金を巻き戻す（lost update）。
            if (!this.applyBalanceDelta(id, a)) {
               // 国庫に入っていないのに所持金だけ減ると事故なので返す。
               EconomyHook.getEconomy().depositPlayer(p, a);
               p.sendMessage(Component.text("寄付処理に失敗しました。時間をおいて試してください。", NamedTextColor.RED));
               return;
            }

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
         // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
         if (!this.plugin.getRoleManager().hasPermissionFresh(p.getUniqueId(), id, RolePermission.TREASURY_WITHDRAW)) {
            p.sendMessage(Component.text("国庫からの引き出し権限がありません。", NamedTextColor.RED));
         } else if (!isValidAmount(a)) {
            p.sendMessage(Component.text("無効な金額です。", NamedTextColor.RED));
         } else if (n.getBalance() < a) {
            p.sendMessage(Component.text("国庫の残高が不足しています。(現在国庫残高: " + String.format("%,.0f", n.getBalance()) + "円)", NamedTextColor.RED));
         } else {
            // 相対 SQL で引く（lost update 防止）。DB に書けたことを確認してから渡す。
            if (!this.applyBalanceDelta(id, -a)) {
               p.sendMessage(Component.text("引き出し処理に失敗しました。時間をおいて試してください。", NamedTextColor.RED));
               return;
            }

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
            // 相対 SQL で減らす（lost update 防止）。
            if (!this.applyDebtDelta(id, -act)) {
               // 借金が減っていないのに所持金だけ減ると事故なので返す。
               EconomyHook.getEconomy().depositPlayer(p, act);
               p.sendMessage(Component.text("返済処理に失敗しました。時間をおいて試してください。", NamedTextColor.RED));
               return;
            }

            p.sendMessage(Component.text(act + "円 返済しました。", NamedTextColor.GREEN));
         }
      } else {
         p.sendMessage(Component.text("借金はありません。", NamedTextColor.RED));
      }
   }

   public void upgradeNation(Player l) {
      Nation n = this.getNationByLeader(l.getUniqueId());
      if (n == null) {
         // 以前はここで無言で return しており、コマンドが壊れているようにしか見えなかった。
         l.sendMessage(Component.text("レベルアップは国家の代表のみが実行できます。", NamedTextColor.RED));
         return;
      }

      if (n.getParentNationId() != -1) {
         l.sendMessage(Component.text("属領は独立するまでレベルアップできません。", NamedTextColor.RED));
         return;
      }

      // 別サーバーで直前にレベルが上がっていると、古いキャッシュから計算した next で
      // 巻き戻し＋二重課金になる。判定の前に DB の最新値へ合わせる。
      Nation reloaded = this.reloadNation(n.getId());
      if (reloaded == null) {
         l.sendMessage(Component.text("国家のデータを読み直せませんでした。時間をおいて試してください。", NamedTextColor.RED));
         return;
      }

      n = reloaded;
      int next = n.getLevel() + 1;
      if (next > 10) {
         l.sendMessage(Component.text("既に最大レベルに達しています。", NamedTextColor.RED));
         return;
      }

      int members = this.getMemberCount(n.getId());
      int currentCap = 5 + Math.max(0, members - 1);
      if (currentCap > 10) {
         currentCap = 10;
      }

      if (next > currentCap) {
         l.sendMessage(Component.text("現在、国民数不足によりレベル上限が制限されています。国民を勧誘して上限を解放してください。(現在上限: Lv." + currentCap + ")", NamedTextColor.RED));
         return;
      }

      double cost = this.plugin.getConfigManager().getLevelUpCost(next);
      if (n.getBalance() < cost) {
         l.sendMessage(Component.text("国庫資金不足！", NamedTextColor.RED));
         return;
      }

      // 費用は相対 SQL で引き、レベルは単独 UPDATE で書く。メモリ上の Nation から
      // 全列を書き戻すと、古いキャッシュを持つ別サーバーの書き込みが他鯖のレベル・国庫を
      // 巻き戻す（lost update）。hub で上げたレベルが main で消えるのはこれが原因だった。
      if (!this.applyBalanceDelta(n.getId(), -cost)) {
         l.sendMessage(Component.text("レベルアップ処理に失敗しました。時間をおいて試してください。", NamedTextColor.RED));
         return;
      }

      if (!this.setLevelAbsolute(n.getId(), next)) {
         // 費用だけ引けてレベルが書けなかったときは返金する。片方だけ通すと丸損になる。
         this.applyBalanceDelta(n.getId(), cost);
         l.sendMessage(Component.text("レベルアップ処理に失敗しました。時間をおいて試してください。", NamedTextColor.RED));
         return;
      }

      // applyBalanceDelta / setLevelAbsolute の reload で cache のオブジェクトは
      // 差し替わっているので、表示は取り直した最新値で行う。
      Nation updated = this.getNation(n.getId());

      // レベルアップで領土は広がらない。上限が増えるだけで、実際に取るのは /nation claim。
      int max = this.getMaxChunks(updated != null ? updated : n);
      int owned = this.plugin.getTerritoryManager().getChunkCount(n.getId());
      l.sendMessage(Component.text("レベル Lv." + next + " にアップ！", NamedTextColor.GREEN));
      l.sendMessage(
         Component.text("領有できるチャンクの上限が " + max + " になりました。（現在 " + owned + " / " + max + "）", NamedTextColor.AQUA)
      );
      l.sendMessage(Component.text("領土を広げるには、広げたいチャンクに立って /nation claim を実行してください。", NamedTextColor.GRAY));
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
         } else if (!this.disbandInternal(n, l.getName())) {
            l.sendMessage(Component.text("国家の解散に失敗しました。時間をおいて試すか、管理者に連絡してください。", NamedTextColor.RED));
         } else {
            l.sendMessage(Component.text("国家を解散しました。", NamedTextColor.YELLOW));
         }
      }
   }

   /**
    * 管理者用の強制解散。借金チェックを行わない。
    *
    * <p>交戦中は拒否する。ただし WarManager の戦争一覧は鯖ごとのメモリなので、
    * この鯖から見えない戦争までは検出できない（設計書の残リスク）。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String adminDisband(CommandSender actor, int nationId) {
      Nation n = this.cache.get(nationId);
      if (n == null) {
         return "その国家は存在しません。";
      }

      War war = this.plugin.getWarManager().getWarAsMember(nationId);
      if (war != null && war.getStatus() != War.WarStatus.ENDED) {
         return "国家「" + n.getName() + "」は交戦中のため解散できません。先に戦争を終了してください。";
      }

      String name = n.getName();
      if (!this.disbandInternal(n, actor.getName())) {
         return "国家「" + name + "」の解散に失敗しました。コンソールのログを確認してください。";
      }

      // deleteNation は nation_logs を消さないので、解散後もこの行は監査の手掛かりとして残る。
      this.plugin.getLogManager().log(nationId, "ADMIN", actor.getName() + " が強制解散。");
      return null;
   }

   /**
    * 解散の本体。通常解散（{@link #deleteNation}）と強制解散（{@link #adminDisband}）で共通。
    * 借金の有無や交戦中かどうかの判定は呼び出し側が行う。
    *
    * <p>従来は nations / player_stats / territory しか片付けておらず、解散した国を親に持つ
    * 属領が「消えた親」を参照し続けて独立操作が永久に無反応になる等の穴があった。
    * 属領の親ID解除・連合の加盟行・講和待ちの後始末も同一トランザクションで行う。
    * 素で流すと途中で落ちたときに「国は消えたが所属と領土は残っている」状態ができる。
    *
    * @return コミットできたら true
    */
   private boolean disbandInternal(Nation n, String actorName) {
      List<UUID> formerMembers = this.getNationMembers(n.getId());
      boolean done = this.plugin.getDatabaseManager().inTransaction("国家 " + n.getId() + " の解散", conn -> {
         try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {nations} WHERE id = ?"))) {
            ps.setInt(1, n.getId());
            ps.executeUpdate();
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET nation_id = -1, contribution = 0, role_id = -1 WHERE nation_id = ?"))) {
            ps.setInt(1, n.getId());
            ps.executeUpdate();
         }

         // ロール定義。残すと ID が再利用されたときに別の国へ古いロールが現れる。
         try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {nation_roles} WHERE nation_id = ?"))) {
            ps.setInt(1, n.getId());
            ps.executeUpdate();
         }

         this.plugin.getTerritoryManager().deleteTerritoryOf(conn, n.getId());

         // この国を親に持つ属領を独立扱いにする。残すと消えた親を指し続ける。
         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET parent_nation_id = -1 WHERE parent_nation_id = ?"))) {
            ps.setInt(1, n.getId());
            ps.executeUpdate();
         }

         // 連合の加盟行。残すと消えた国が加盟国として数えられ続ける。
         try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {alliance_members} WHERE nation_id = ?"))) {
            ps.setInt(1, n.getId());
            ps.executeUpdate();
         }

         // 講和待ち。勝者側・敗者側のどちらにいても、国が消えれば無効。
         try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {pending_treaties} WHERE winner_id = ? OR loser_id = ?"))) {
            ps.setInt(1, n.getId());
            ps.setInt(2, n.getId());
            ps.executeUpdate();
         }
      });

      if (!done) {
         return false;
      }

      // コミットが通ってからメモリを合わせる。先に消すと、失敗したときに DB と食い違う。
      for (UUID member : formerMembers) {
         this.playerNationCache.put(member, -1);
      }

      this.plugin.getRoleManager().invalidateNation(n.getId());

      for (Nation colony : this.getColonies(n.getId())) {
         colony.setParentNationId(-1);
      }

      this.plugin.getTerritoryManager().forgetTerritoryOf(n.getId());
      this.removeCoreBlock(n);
      this.unindexCore(n);
      this.cache.remove(n.getId());
      // alliance_members はこの鯖の AllianceManager のキャッシュにも載っているので、読み直して合わせる。
      this.plugin.getAllianceManager().load();
      this.plugin.getLogger().info("国家「" + n.getName() + "」(ID: " + n.getId() + ") を解散しました（実行: " + actorName + "）。");
      return true;
   }

   /**
    * 管理者が代表を交代させる。対象はオフラインでもよい。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String adminSetLeader(int nationId, UUID newLeader) {
      Nation n = this.cache.get(nationId);
      if (n == null) {
         return "その国家は存在しません。";
      }

      // 所属確認はキャッシュではなく DB を見る（別サーバーで加入した直後でも通るように）。
      if (!this.getNationMembers(nationId).contains(newLeader)) {
         return "そのプレイヤーは国家「" + n.getName() + "」の国民ではありません。";
      }

      if (n.getLeaderUUID().equals(newLeader)) {
         return "そのプレイヤーは既に国家「" + n.getName() + "」の代表です。";
      }

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET leader_uuid = ? WHERE id = ?"));
      ) {
         ps.setString(1, newLeader.toString());
         ps.setInt(2, nationId);
         if (ps.executeUpdate() == 0) {
            return "国家「" + n.getName() + "」の行が DB に見つかりませんでした。";
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " の代表交代に失敗しました: " + e.getMessage());
         return "代表の交代に失敗しました。時間をおいて試してください。";
      }

      // Nation.leaderUUID は final なので、DB から読み直してオブジェクトごと差し替える。
      this.reloadNation(nationId);
      return null;
   }

   /**
    * 国家の低頻度な状態列を書き戻す。対象は parent_nation_id / colonized_at /
    * immune_until / cap_warn_since のみ。
    *
    * <p><b>{@code level}・{@code balance}・{@code debt} は意図的に書かない。</b>
    * 3サーバーが同じ DB を共有しているのに cache は起動時にしか読まれないため、
    * メモリ上の Nation から全列を UPDATE すると、古いキャッシュを持つ鯖の書き込みが
    * 他鯖のレベルアップや入出金を丸ごと巻き戻していた（lost update）。
    * 金額は {@link #applyBalanceDelta} / {@link #applyDebtDelta}、レベルは
    * {@link #setLevelAbsolute} の単独 UPDATE を使うこと。
    *
    * <p>ここに残した4列の lost update は頻度が低く金銭被害にならないため許容している
    * （設計書 2026-08-07 の残リスク）。
    */
   public void saveNationState(Nation n) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("UPDATE {nations} SET parent_nation_id = ?, colonized_at = ?, immune_until = ?, cap_warn_since = ? WHERE id = ?")
         );
      ) {
         ps.setInt(1, n.getParentNationId());
         ps.setString(2, n.getColonizedAt() != null ? n.getColonizedAt().toString() : null);
         ps.setString(3, n.getImmuneUntil() != null ? n.getImmuneUntil().toString() : null);
         ps.setString(4, n.getCapWarnSince() != null ? n.getCapWarnSince().toString() : null);
         ps.setInt(5, n.getId());
         ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + n.getId() + " のデータ保存に失敗しました: " + e.getMessage());
      }
   }

   /**
    * DB から1国だけ読み直してキャッシュを差し替える。
    *
    * <p>cache は起動時の {@link #load()} でしか埋まらず、他サーバーの変更が見えない。
    * 金額・レベルを書いた直後は必ずこれで手元を最新に合わせ、古い値のまま次の書き込みをして
    * 他鯖の変更を巻き戻す（lost update）のを防ぐ。
    *
    * <p>差し替えなのでオブジェクトごと変わる。呼んだあとは手元の Nation 参照を使い回さず、
    * {@link #getNation(int)} で取り直すこと。
    *
    * @return 最新の Nation。行が消えていたら cache から除いて null。読み直せなかったら手元の値
    */
   public Nation reloadNation(int id) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT * FROM {nations} WHERE id = ?"));
      ) {
         ps.setInt(1, id);
         ResultSet rs = ps.executeQuery();
         if (!rs.next()) {
            // 別サーバーで解散済み。持ち続けると消えた国へ書き込み続ける。
            Nation stale = this.cache.remove(id);
            if (stale != null) {
               this.unindexCore(stale);
            }

            return null;
         }

         Nation fresh = this.readNation(rs);
         Nation stale = this.cache.put(id, fresh);
         if (stale != null) {
            // 別サーバーでコアが移設されていることもあるので、索引も張り替える。
            this.unindexCore(stale);
         }

         this.indexCore(fresh);
         return fresh;
      } catch (SQLException e) {
         // 読めなかったときにキャッシュまで消すと国そのものが見えなくなるので、手元の値で耐える。
         this.plugin.getLogger().warning("国家 " + id + " の再読み込みに失敗しました: " + e.getMessage());
         return this.cache.get(id);
      }
   }

   /**
    * 国名を変更する（1.6.4）。代表だけが実行でき、費用は無料。
    * クールタイムは {@code nation.rename-cooldown-days}（既定7日）で、<b>初回だけは待たずに変えられる</b>。
    *
    * <p>3台が同じ DB を共有しているので、判定は手元のキャッシュではなく
    * <b>読み直した DB の値</b>で行い、書き込みは「読んだときの renamed_at と一致していたら」という
    * 条件付き UPDATE にしてある（compare-and-swap）。2台で同時に叩かれても片方しか通らない。
    * 日時は ISO 文字列で入っているため、大小比較ではなく<b>一致</b>で見ている（桁揺れの影響を受けない）。
    *
    * @return 失敗した理由。成功したら null
    */
   public String renameNation(Player player, String rawName) {
      Nation own = this.getNationByLeader(player.getUniqueId());
      if (own == null) {
         return "国名を変えられるのは国家の代表だけです。";
      }

      String problem = validateNationName(rawName);
      if (problem != null) {
         return problem;
      }

      String name = rawName.trim();
      // 他鯖での改名を取りこぼしたまま判定しないよう、必ず読み直してから見る
      Nation nation = this.reloadNation(own.getId());
      if (nation == null) {
         return "国家が見つかりません。解散された可能性があります。";
      }

      if (nation.getName().equals(name)) {
         return "すでにその名前です。";
      }

      // キャッシュは他鯖の建国を知らないことがあるので、ここは早期の親切表示。最終的な排他は UNIQUE 制約
      Optional<Nation> conflict = this.getNationByName(name);
      if (conflict.isPresent() && conflict.get().getId() != nation.getId()) {
         return "その名前は既に使われています。";
      }

      LocalDateTime now = LocalDateTime.now();
      LocalDateTime last = nation.getRenamedAt();
      int cooldownDays = this.plugin.getConfigManager().renameCooldownDays;
      if (last != null) {
         LocalDateTime usableAt = last.plusDays(cooldownDays);
         if (now.isBefore(usableAt)) {
            return "改名はあと " + describeRemaining(now, usableAt) + " 待つ必要があります。";
         }
      }

      String previous = nation.getName();
      String sql = last == null
         ? "UPDATE {nations} SET name = ?, renamed_at = ? WHERE id = ? AND renamed_at IS NULL"
         : "UPDATE {nations} SET name = ?, renamed_at = ? WHERE id = ? AND renamed_at = ?";

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(sql));
      ) {
         ps.setString(1, name);
         ps.setString(2, now.toString());
         ps.setInt(3, nation.getId());
         if (last != null) {
            ps.setString(4, last.toString());
         }

         if (ps.executeUpdate() != 1) {
            // 条件が外れた＝この隙に別サーバーで改名された
            this.reloadNation(nation.getId());
            return "ほかのサーバーで先に改名されました。もう一度確認してください。";
         }
      } catch (SQLException e) {
         // name は UNIQUE なので、実運用でここに来るのはほぼ名前の重複
         this.plugin.getLogger().warning("国家 " + nation.getId() + " の改名に失敗しました: " + e.getMessage());
         return "その名前は使えませんでした。既に使われている可能性があります。";
      }

      Nation renamed = this.reloadNation(nation.getId());
      String applied = renamed != null ? renamed.getName() : name;
      this.plugin.getLogManager().log(nation.getId(), "NAME", player.getName() + " が国名を「" + previous + "」から「" + applied + "」へ変更。");

      // 全体告知はしない。3台にまたがる告知の仕組みが無く、実行した鯖にだけ流れると誤解を生むため
      Component notice = Component.text("国名が「" + previous + "」から「" + applied + "」に変わりました。", NamedTextColor.AQUA);
      for (UUID member : this.getNationMembers(nation.getId())) {
         Player online = Bukkit.getPlayer(member);
         if (online != null) {
            online.sendMessage(notice);
         }
      }

      return null;
   }

   /**
    * 国名として使えるかを見る。建国時（チャット入力をそのまま INSERT）には無い検査で、
    * 改名で新設したもの。
    *
    * @return 問題の説明。使えるなら null
    */
   private static String validateNationName(String raw) {
      if (raw == null) {
         return "国名を指定してください。";
      }

      String name = raw.trim();
      if (name.isEmpty()) {
         return "国名を指定してください。";
      }

      if (name.length() > NAME_MAX_LENGTH) {
         return "国名は " + NAME_MAX_LENGTH + " 文字までです（指定は " + name.length() + " 文字）。";
      }

      // セクション記号を通すと色付きの国名が作れてしまい、他国になりすませる
      if (name.indexOf('§') >= 0 || name.indexOf('&') >= 0) {
         return "国名に色コード（§ や &）は使えません。";
      }

      for (int i = 0; i < name.length(); i++) {
         char c = name.charAt(i);
         if (Character.isISOControl(c)) {
            return "国名に制御文字は使えません。";
         }
      }

      return null;
   }

   /** 「3日4時間」「12分」のような残り時間の文字列。0 に近いときは「まもなく」。 */
   private static String describeRemaining(LocalDateTime from, LocalDateTime to) {
      long minutes = java.time.Duration.between(from, to).toMinutes();
      if (minutes <= 0L) {
         return "まもなく";
      }

      long days = minutes / 1440L;
      long hours = minutes % 1440L / 60L;
      if (days > 0L) {
         return days + "日" + (hours > 0L ? hours + "時間" : "");
      }

      return hours > 0L ? hours + "時間" + minutes % 60L + "分" : minutes + "分";
   }

   /**
    * 他サーバーでの改名・建国を取り込む（1.6.4）。
    *
    * <p>cache は起動時の {@link #load()} でしか埋まらないため、別サーバーで改名しても
    * こちらには古い名前が残り続ける（{@code /nation list}・GUI・PvP の警告など表示のすべてに出る）。
    * 60秒ごとに id と名前だけを読み、変わっていた国だけメインスレッドで差し替える。
    *
    * <p>クエリは1周期あたり1本で、行数は国家数ぶんだけ。DB 待ちでメインスレッドを止めないよう
    * 読み取りは非同期、キャッシュへの反映はメインスレッドで行う（{@code WarSyncManager} と同じ作法）。
    */
   public void startNameSyncTask() {
      Bukkit.getScheduler()
         .runTaskTimerAsynchronously(
            this.plugin,
            () -> {
               Map<Integer, String> fresh = new HashMap<>();

               try (
                  Connection conn = this.plugin.getDatabaseManager().getConnection();
                  Statement stmt = conn.createStatement();
                  ResultSet rs = stmt.executeQuery(this.sql("SELECT id, name FROM {nations}"));
               ) {
                  while (rs.next()) {
                     fresh.put(rs.getInt("id"), rs.getString("name"));
                  }
               } catch (SQLException e) {
                  this.plugin.getLogger().warning("国名の同期に失敗しました: " + e.getMessage());
                  return;
               }

               Bukkit.getScheduler().runTask(this.plugin, () -> this.applySyncedNames(fresh));
            },
            NAME_SYNC_PERIOD_TICKS,
            NAME_SYNC_PERIOD_TICKS
         );
   }

   /** メインスレッドで呼ぶこと。cache は ConcurrentHashMap ではないので非同期から触らない。 */
   private void applySyncedNames(Map<Integer, String> fresh) {
      int loadedNew = 0;

      for (Map.Entry<Integer, String> entry : fresh.entrySet()) {
         Nation known = this.cache.get(entry.getKey());
         if (known == null) {
            // 別サーバーで建国された国。全列が要るので id 指定で読み直す。
            // 1周期に読む数を絞る（取りこぼしても次の周期で拾えるため、急ぐ必要がない）
            if (loadedNew < NAME_SYNC_MAX_NEW_PER_PASS) {
               loadedNew++;
               this.reloadNation(entry.getKey());
            }
            continue;
         }

         if (!known.getName().equals(entry.getValue())) {
            this.plugin.getLogger().info("他サーバーでの改名を取り込みました: 「" + known.getName() + "」→「" + entry.getValue() + "」");
            known.setName(entry.getValue());
         }
      }
   }

   /**
    * 国庫へ差分を加える（負なら引く）。
    *
    * <p>「setBalance してから全列 UPDATE」だと、古いキャッシュを持つ別サーバーの書き込みが
    * 他鯖の入出金を巻き戻す（lost update）。相対 SQL（{@code SET balance = balance + ?}）なら
    * どのサーバーから書いても合計が合う。書いた直後に {@link #reloadNation(int)} で
    * 手元のキャッシュを最新へ合わせる。
    *
    * @return UPDATE が1行に効いたら true
    */
   public boolean applyBalanceDelta(int nationId, double delta) {
      return this.updateNationDouble(nationId, "balance = balance + ?", delta, "国庫の増減");
   }

   /** 借金へ差分を加える（負なら返済）。相対 SQL にする理由は {@link #applyBalanceDelta} と同じ。 */
   public boolean applyDebtDelta(int nationId, double delta) {
      return this.updateNationDouble(nationId, "debt = debt + ?", delta, "借金の増減");
   }

   /**
    * 国庫を絶対値で設定する。管理者コマンド専用。
    * 通常の入出金で使うと相対 SQL の意味が無くなるので、必ず {@link #applyBalanceDelta} を使うこと。
    */
   public boolean setBalanceAbsolute(int nationId, double value) {
      return this.updateNationDouble(nationId, "balance = ?", value, "国庫の設定");
   }

   /** 借金を絶対値で設定する。管理者コマンド専用。 */
   public boolean setDebtAbsolute(int nationId, double value) {
      return this.updateNationDouble(nationId, "debt = ?", value, "借金の設定");
   }

   /**
    * レベルを単独 UPDATE で書く。
    *
    * <p>{@link #saveNationState} が level を書かないのは、全列一括だと別サーバーで行った
    * レベルアップを巻き戻す（lost update）ため。レベルの変更は必ずここを通す。
    *
    * @return UPDATE が1行に効いたら true
    */
   public boolean setLevelAbsolute(int nationId, int level) {
      boolean changed;

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET level = ? WHERE id = ?"));
      ) {
         ps.setInt(1, level);
         ps.setInt(2, nationId);
         changed = ps.executeUpdate() > 0;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のレベル設定に失敗しました: " + e.getMessage());
         return false;
      }

      // 書いた直後に読み直し、他サーバーの変更も含めた最新値へキャッシュを合わせる。
      this.reloadNation(nationId);
      return changed;
   }

   /** 金額列の更新の共通部。setClause には定数文字列だけを渡すこと（外部入力を混ぜない）。 */
   private boolean updateNationDouble(int nationId, String setClause, double value, String what) {
      boolean changed;

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nations} SET " + setClause + " WHERE id = ?"));
      ) {
         ps.setDouble(1, value);
         ps.setInt(2, nationId);
         changed = ps.executeUpdate() > 0;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " の" + what + "に失敗しました: " + e.getMessage());
         return false;
      }

      // 書いた直後に読み直し、他サーバーの変更も含めた最新値へキャッシュを合わせる。
      this.reloadNation(nationId);
      return changed;
   }

   /**
    * 自分の意思で国を脱退する。
    *
    * <p>以前は「未所属」も「代表なので抜けられない」も<b>無言で無視</b>していたため、
    * プレイヤーからはコマンドが壊れているようにしか見えなかった。理由を必ず返す。
    */
   public void quitNation(Player p) {
      int nid = this.getPlayerNationId(p.getUniqueId());
      if (nid == -1) {
         p.sendMessage(Component.text("あなたはどの国家にも所属していません。", NamedTextColor.RED));
         return;
      }

      Nation n = this.cache.get(nid);
      if (n != null && n.getLeaderUUID().equals(p.getUniqueId())) {
         p.sendMessage(Component.text("代表は脱退できません。国家を解散するか、先に代表を交代してください。", NamedTextColor.RED));
         return;
      }

      String nationName = n != null ? n.getName() : "国家";
      if (!this.detachMember(p.getUniqueId(), nid)) {
         p.sendMessage(Component.text("脱退処理に失敗しました。時間をおいて試してください。", NamedTextColor.RED));
         return;
      }

      p.sendMessage(Component.text("国家「" + nationName + "」を脱退しました。", NamedTextColor.YELLOW));
      this.notifyNationMembers(nid, Component.text("[脱退] " + p.getName() + " が国家を脱退しました。", NamedTextColor.YELLOW), p.getUniqueId());
      this.plugin.getLogManager().log(nid, "JOIN", p.getName() + " が脱退。");
      this.checkCapOnMemberChange(nid);
   }

   /**
    * 国民を除名する。実行できるのは除名権限を持つ国民（代表は常に持つ）。
    *
    * <p>対象はオフラインでもよい（名前でその国の国民一覧から引く）。
    *
    * @return 失敗した理由の文言。成功したら null
    */
   public String kickMember(Player actor, String targetName) {
      int nid = this.getPlayerNationId(actor.getUniqueId());
      Nation n = this.getNation(nid);
      if (n == null) {
         return "国家に所属していません。";
      }

      // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
      if (!this.plugin.getRoleManager().hasPermissionFresh(actor.getUniqueId(), nid, RolePermission.KICK)) {
         return "国民の除名権限がありません。";
      }

      if (targetName == null || targetName.isBlank()) {
         return "除名する国民の名前を指定してください。（/nation kick <名前>）";
      }

      UUID targetUuid = null;
      String resolvedName = targetName;

      for (UUID member : this.getNationMembers(n.getId())) {
         String name = Bukkit.getOfflinePlayer(member).getName();
         if (name != null && name.equalsIgnoreCase(targetName)) {
            targetUuid = member;
            resolvedName = name;
            break;
         }
      }

      if (targetUuid == null) {
         return "「" + targetName + "」は国家「" + n.getName() + "」の国民ではありません。";
      }

      if (targetUuid.equals(actor.getUniqueId())) {
         return "自分を除名することはできません。国家を解散する場合は管理メニューから行ってください。";
      }

      if (n.getLeaderUUID().equals(targetUuid)) {
         return "国家代表を除名することはできません。";
      }

      // 序列は代表以外にだけ適用する（getRolePriority は代表でも 0 を返すため、代表を通すには除外が要る）。
      if (!n.getLeaderUUID().equals(actor.getUniqueId())
         && this.plugin.getRoleManager().getRolePriority(nid, actor.getUniqueId()) <= this.plugin.getRoleManager().getRolePriority(nid, targetUuid)) {
         return "自分と同格以上の国民は除名できません。";
      }

      if (!this.detachMember(targetUuid, n.getId())) {
         return "除名処理に失敗しました。時間をおいて試してください。";
      }

      actor.sendMessage(Component.text(resolvedName + " を国家「" + n.getName() + "」から除名しました。", NamedTextColor.YELLOW));

      Player target = Bukkit.getPlayer(targetUuid);
      if (target != null) {
         target.sendMessage(
            Component.text("国家「" + n.getName() + "」から除名されました。", NamedTextColor.RED).decorate(TextDecoration.BOLD)
         );
      }

      this.notifyNationMembers(
         n.getId(), Component.text("[除名] " + resolvedName + " が国家から除名されました。", NamedTextColor.YELLOW), actor.getUniqueId()
      );
      this.plugin.getLogManager().log(n.getId(), "JOIN", resolvedName + " を除名（実行: " + actor.getName() + "）。");
      this.checkCapOnMemberChange(n.getId());
      return null;
   }

   /**
    * 所属を外して貢献度とロールをリセットする。脱退・除名・管理者の強制除名（/n admin member remove）で共通。
    *
    * @return 書き込めたら true
    */
   public boolean detachMember(UUID uuid, int nationId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET nation_id = -1, contribution = 0, role_id = -1 WHERE uuid = ?"));
      ) {
         ps.setString(1, uuid.toString());
         ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " からの所属解除に失敗しました (" + uuid + "): " + e.getMessage());
         return false;
      }

      // DB が通ってからキャッシュを合わせる。逆にすると失敗時に DB と食い違う。
      this.playerNationCache.put(uuid, -1);
      this.plugin.getRoleManager().invalidatePlayer(uuid);
      return true;
   }

   /** その国のオンライン国民へ通知する。{@code except} は除外する（本人には別の文面を出すため）。 */
   private void notifyNationMembers(int nationId, Component message, UUID except) {
      for (Player member : Bukkit.getOnlinePlayers()) {
         if (except != null && member.getUniqueId().equals(except)) {
            continue;
         }

         if (this.isPlayerInNation(member, nationId)) {
            member.sendMessage(message);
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
               this.saveNationState(n);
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
            this.saveNationState(n);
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
               // setLevelAbsolute の reload は行が消えていると cache から remove するため、
               // cache.values() を直接回すと ConcurrentModificationException になりうる。写しを回す。
               for (Nation n : new ArrayList<>(this.cache.values())) {
                  int members = this.getMemberCount(n.getId());
                  int currentCap = 5 + Math.max(0, members - 1);
                  if (currentCap > 10) {
                     currentCap = 10;
                  }

                  if (n.getLevel() > currentCap) {
                     if (n.getCapWarnSince() == null) {
                        n.setCapWarnSince(LocalDateTime.now());
                        this.saveNationState(n);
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
                        //
                        // 警告解除を先に書く。setLevelAbsolute の reload が DB から読み直すので、
                        // 順序を逆にすると cap_warn_since が古い値へ戻ってしまう。
                        n.setCapWarnSince(null);
                        this.saveNationState(n);
                        this.setLevelAbsolute(n.getId(), currentCap);

                        // reload で cache のオブジェクトは差し替わっている。表示は最新値から。
                        Nation updated = this.getNation(n.getId());
                        int max = this.getMaxChunks(updated != null ? updated : n);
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
                     this.saveNationState(n);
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
    * {@code /nation home} の詠唱を始める。
    *
    * <p>行き先はここでは覚えない。詠唱中に nexus でコアが動くことがあるので、
    * 完了時にその時点のコア位置から取り直す。
    */
   public void startHomeWarmup(Player player) {
      if (this.isHomeWarmingUp(player.getUniqueId())) {
         player.sendMessage(Component.text("すでに移動待機中です。", NamedTextColor.YELLOW));
         return;
      }

      int seconds = this.plugin.getConfigManager().homeWarmupSeconds;
      this.homeWarmups.put(player.getUniqueId(), new HomeWarmup(System.currentTimeMillis(), player.getLocation()));
      player.sendMessage(Component.text("[移動] " + seconds + " 秒後に国家の中心へ移動します。それまで動かないでください。", NamedTextColor.AQUA));
      player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_HARP, 1.0F, 1.0F);
   }

   /**
    * 詠唱を打ち切る。
    *
    * @param reason 本人に見せる理由。null なら黙って消す（オフラインなど）
    */
   public void cancelHomeWarmup(UUID uuid, String reason) {
      if (this.homeWarmups.remove(uuid) == null) {
         return;
      }

      Player player = Bukkit.getPlayer(uuid);
      if (player != null && reason != null) {
         player.sendMessage(Component.text("[移動] " + reason, NamedTextColor.RED));
         player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7F, 0.6F);
      }
   }

   public boolean isHomeWarmingUp(UUID uuid) {
      return this.homeWarmups.containsKey(uuid);
   }

   /**
    * 詠唱を 5 tick ごとに見張る。
    *
    * <p>判定の順序は変えないこと。特に<b>ワールドの変化は距離の判定より前</b>に置く。
    * 別ワールド同士の {@link Location#distance} は IllegalArgumentException を投げるため。
    * 完了判定を tick の数ではなく実時間で行っているので、サーバーが止まっている間に
    * 詠唱が進んでしまうこともない。
    */
   public void startHomeWarmupTask() {
      Bukkit.getScheduler()
         .runTaskTimer(
            this.plugin,
            () -> {
               long now = System.currentTimeMillis();
               long totalMillis = this.plugin.getConfigManager().homeWarmupSeconds * 1000L;

               for (Map.Entry<UUID, HomeWarmup> entry : this.homeWarmups.entrySet()) {
                  UUID uuid = entry.getKey();
                  HomeWarmup warmup = entry.getValue();

                  // 自分より新しい詠唱に置き換わっていたら、この回は黙って降りる
                  HomeWarmup latest = this.homeWarmups.get(uuid);
                  if (latest == null || latest.startedAt() != warmup.startedAt()) {
                     continue;
                  }

                  Player player = Bukkit.getPlayer(uuid);
                  if (player == null || !player.isOnline()) {
                     // 切断の後始末はここで吸収する（PlayerQuitEvent は使わない）
                     this.homeWarmups.remove(uuid, warmup);
                     continue;
                  }

                  Location origin = warmup.origin();
                  Location here = player.getLocation();
                  // ワールド判定は距離判定より必ず前に置く（異世界間の距離は取れない）
                  if (origin.getWorld() == null || here.getWorld() == null || !here.getWorld().equals(origin.getWorld())) {
                     this.cancelHomeWarmup(uuid, "ワールドが変わったため移動をキャンセルしました。");
                     continue;
                  }

                  if (here.distance(origin) > HOME_WARMUP_TOLERANCE) {
                     this.cancelHomeWarmup(uuid, "移動したため国家の中心への移動をキャンセルしました。");
                     continue;
                  }

                  long elapsed = now - warmup.startedAt();
                  if (elapsed < totalMillis) {
                     // 残り秒の表示が変わったときだけ知らせる。
                     // アクションバーは領土表示や domcore の警告と奪い合ってチカつくので使わない。
                     int remaining = (int)Math.ceil((totalMillis - elapsed) / 1000.0);
                     int previous = (int)Math.ceil((totalMillis - elapsed + HOME_WARMUP_STEP_MILLIS) / 1000.0);
                     if (remaining > 0 && remaining != previous) {
                        player.sendMessage(Component.text("[移動] 国家の中心へ移動中... " + remaining + " 秒", NamedTextColor.AQUA));
                     }

                     continue;
                  }

                  // 判定の途中で詠唱がやり直されていたら、こちらの回は実行しない
                  if (this.homeWarmups.remove(uuid, warmup)) {
                     this.finishHomeWarmup(player);
                  }
               }
            },
            HOME_WARMUP_STEP_TICKS,
            HOME_WARMUP_STEP_TICKS
         );
   }

   /**
    * 詠唱の完了処理。
    *
    * <p>行き先はこの時点のコア位置から組み直す。詠唱中に脱退・解散・コア破壊が起きていた場合は
    * ここで弾く（開始時に組んだ行き先をそのまま使うと、既に無い国の座標へ飛ばしてしまう）。
    */
   private void finishHomeWarmup(Player player) {
      if (!player.isOnline() || player.isDead()) {
         return;
      }

      int nid = this.getPlayerNationId(player.getUniqueId());
      if (nid == -1) {
         player.sendMessage(Component.text("[移動] 国家に所属しなくなったため、移動を中止しました。", NamedTextColor.RED));
         return;
      }

      Nation n = this.getNation(nid);
      if (n == null || n.getCoreLocation() == null || n.getCoreLocation().getWorld() == null) {
         player.sendMessage(Component.text("[移動] 国家の中心が見つからないため、移動を中止しました。", NamedTextColor.RED));
         return;
      }

      Location core = n.getCoreLocation();
      Location dest = new Location(
         core.getWorld(),
         core.getBlockX() + 0.5,
         core.getBlockY() + 1,
         core.getBlockZ() + 0.5,
         player.getLocation().getYaw(),
         player.getLocation().getPitch()
      );
      player.teleport(dest);
      player.sendMessage(Component.text("国家「" + n.getName() + "」の中心へ移動しました。", NamedTextColor.GREEN));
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
         // 相対 SQL で引く（lost update 防止）。reloadNation が走るが、コアは直前に
         // DB へ保存済みなので、読み直しても位置は巻き戻らない。
         this.applyBalanceDelta(n.getId(), -cost);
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
      int nid = this.getPlayerNationId(p.getUniqueId());
      Nation n = this.getNation(nid);
      if (n == null) {
         return "国家に所属していません。";
      }

      // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
      if (!this.plugin.getRoleManager().hasPermissionFresh(p.getUniqueId(), nid, RolePermission.CLAIM)) {
         return "領土の取得権限がありません。";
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
      int nid = this.getPlayerNationId(p.getUniqueId());
      Nation n = this.getNation(nid);
      if (n == null) {
         return "国家に所属していません。";
      }

      // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
      if (!this.plugin.getRoleManager().hasPermissionFresh(p.getUniqueId(), nid, RolePermission.UNCLAIM)) {
         return "領土の放棄権限がありません。";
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
