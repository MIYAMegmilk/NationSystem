package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.NationRole;
import com.example.nationsystem.models.RolePermission;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Player;

/**
 * 国家ロールの管理と権限判定（v1.3）。
 *
 * <p>権限判定は両メソッドとも同じ意味論で、この順に評価する。
 * <ol>
 *   <li>対象国の代表 → 常に true（代表はロールの対象外）</li>
 *   <li>非国民 → false</li>
 *   <li>機能フラグ（{@code features.nation-roles}）OFF →
 *       {@link RolePermission#DEFAULT_MEMBER_MASK} で判定（= v1.2 と同じ挙動）</li>
 *   <li>フラグON・無役（role_id = -1）または孤児（ロール行が引けない）→ 同上</li>
 *   <li>ロールあり → ロールの perms とビット照合</li>
 * </ol>
 *
 * <p><b>不変条件: ロールは {@code nation_roles.nation_id == player_stats.nation_id}
 * のときだけ有効。</b>脱退・移籍で国が変わった行が古い role_id を持っていても、
 * 判定クエリの JOIN 条件がこれを弾くので他国のロールが効くことはない。
 * 書き込み系も全て {@code WHERE ... AND nation_id = ?} で国を跨いだ誤操作を防ぐ。
 *
 * <p>ロール自体はキャッシュせず毎回 DB を読む（低頻度なコマンド操作のみ）。
 * キャッシュするのはプレイヤーごとの実効権限だけで、コンテナ開閉のような
 * 高頻度パス（{@link #hasPermission}）が使う。金銭・コマンドは
 * {@link #hasPermissionFresh} で毎回 DB を見る。
 */
public class RoleManager {
   /** 1国あたりのロール数の上限。 */
   private static final int MAX_ROLES_PER_NATION = 10;
   /** ロール名の最大文字数。 */
   private static final int NAME_MAX_LENGTH = 16;
   /** 優先度の下限・上限。大きいほど上位。 */
   private static final int PRIORITY_MIN = 0;
   private static final int PRIORITY_MAX = 999;

   private final NationPlugin plugin;
   /**
    * プレイヤー → 実効権限のキャッシュ。{@link #hasPermission} のミス時に埋める。
    *
    * <p>{@code effectivePerms} には機能フラグを織り込まない（ロールが引けたら
    * その perms、無役・孤児なら DEFAULT_MEMBER_MASK）。フラグは判定のたびに見るので、
    * ON/OFF を切り替えてもキャッシュを消す必要はない。
    */
   private final ConcurrentHashMap<UUID, CachedPerms> cache = new ConcurrentHashMap<>();

   /** 所属国と実効権限のペア。無所属は nationId = -1。 */
   private record CachedPerms(int nationId, long effectivePerms) {
   }

   /** プリセットロールの定義。 */
   private record Preset(String name, int priority, long perms) {
   }

   private static final Preset[] PRESETS = new Preset[]{
      new Preset("大臣", 90, RolePermission.ALL_MASK ^ RolePermission.WAR_DECLARE.mask()),
      new Preset("騎士", 50, RolePermission.INVITE.mask() | RolePermission.CONTAINER_ACCESS.mask()),
      new Preset("市民", 10, RolePermission.CONTAINER_ACCESS.mask())
   };

   public RoleManager(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /** ロール機能が有効か。{@code features.nation-roles} の実効値。 */
   public boolean isEnabled() {
      return this.plugin.getConfigManager().nationRolesEnabled;
   }

   /**
    * キャッシュを使った権限判定。コンテナ開閉のような高頻度パス用。
    *
    * <p>DB に届かないときは fail-open（DEFAULT_MEMBER_MASK で判定）。
    * DB 障害のたびに全員のチェストが開かなくなるのを避ける。所属の確認だけは
    * NationManager 側のキャッシュで行うので、非国民が通ることはない。
    */
   public boolean hasPermission(Player p, int nationId, RolePermission perm) {
      UUID uuid = p.getUniqueId();
      if (this.isLeader(uuid, nationId)) {
         return true;
      }

      CachedPerms cached = this.cache.get(uuid);
      if (cached == null) {
         try {
            cached = this.queryPerms(uuid);
            this.cache.put(uuid, cached);
         } catch (SQLException e) {
            this.plugin.getLogger().warning("権限の読み込みに失敗しました。既定権限で判定します: " + e.getMessage());
            if (this.plugin.getNationManager().getPlayerNationId(uuid) != nationId) {
               return false;
            }

            return (RolePermission.DEFAULT_MEMBER_MASK & perm.mask()) != 0L;
         }
      }

      if (cached.nationId() != nationId) {
         return false;
      }

      long mask = this.isEnabled() ? cached.effectivePerms() : RolePermission.DEFAULT_MEMBER_MASK;
      return (mask & perm.mask()) != 0L;
   }

   /**
    * 毎回 DB を見る権限判定。金銭・コマンドの実行判定用。
    *
    * <p>DB に届かないときは fail-closed（false）。ただし代表判定は DB に依らないので先に通す。
    */
   public boolean hasPermissionFresh(UUID uuid, int nationId, RolePermission perm) {
      if (this.isLeader(uuid, nationId)) {
         return true;
      }

      CachedPerms fresh;
      try {
         fresh = this.queryPerms(uuid);
      } catch (SQLException e) {
         this.plugin.getLogger().warning("権限の確認に失敗しました。安全側に倒して拒否します: " + e.getMessage());
         return false;
      }

      if (fresh.nationId() != nationId) {
         return false;
      }

      long mask = this.isEnabled() ? fresh.effectivePerms() : RolePermission.DEFAULT_MEMBER_MASK;
      return (mask & perm.mask()) != 0L;
   }

   /**
    * ロールを作成する。初期権限は {@link RolePermission#DEFAULT_MEMBER_MASK}。
    * ゼロから始めると、ロールを付けた瞬間にコンテナ権を失う事故になるため。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String createRole(int nationId, String name, int priority) {
      if (this.plugin.getNationManager().getNation(nationId) == null) {
         return "その国家は存在しません。";
      }

      String nameError = this.validateName(name);
      if (nameError != null) {
         return nameError;
      }

      String priorityError = this.validatePriority(priority);
      if (priorityError != null) {
         return priorityError;
      }

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         // 重複はコードで拒否する（DB に UNIQUE は張らない方針）。
         if (this.findRole(conn, nationId, name) != null) {
            return "ロール「" + name + "」は既に存在します。";
         }

         if (this.countRoles(conn, nationId) >= MAX_ROLES_PER_NATION) {
            return "ロールは1国あたり " + MAX_ROLES_PER_NATION + " 個までです。";
         }

         this.insertRole(conn, nationId, name, priority, RolePermission.DEFAULT_MEMBER_MASK);
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール作成に失敗しました: " + e.getMessage());
         return "ロールの作成に失敗しました。時間をおいて試してください。";
      }

      return null;
   }

   /**
    * ロールを削除する。持ち主の role_id を先に外してから行を消す。
    * 逆順だと途中で失敗したときに、存在しないロールを指す国民（孤児）が残る。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String deleteRole(int nationId, String name) {
      NationRole role = this.getRole(nationId, name);
      if (role == null) {
         return "ロール「" + name + "」は存在しません。";
      }

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET role_id = -1 WHERE nation_id = ? AND role_id = ?"))) {
            ps.setInt(1, nationId);
            ps.setInt(2, role.id());
            ps.executeUpdate();
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {nation_roles} WHERE id = ? AND nation_id = ?"))) {
            ps.setInt(1, role.id());
            ps.setInt(2, nationId);
            ps.executeUpdate();
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール削除に失敗しました: " + e.getMessage());
         return "ロールの削除に失敗しました。時間をおいて試してください。";
      }

      this.invalidateNation(nationId);
      return null;
   }

   /**
    * ロール名を変更する。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String renameRole(int nationId, String oldName, String newName) {
      String nameError = this.validateName(newName);
      if (nameError != null) {
         return nameError;
      }

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         NationRole role = this.findRole(conn, nationId, oldName);
         if (role == null) {
            return "ロール「" + oldName + "」は存在しません。";
         }

         NationRole dup = this.findRole(conn, nationId, newName);
         if (dup != null && dup.id() != role.id()) {
            return "ロール「" + newName + "」は既に存在します。";
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nation_roles} SET name = ? WHERE id = ? AND nation_id = ?"))) {
            ps.setString(1, newName);
            ps.setInt(2, role.id());
            ps.setInt(3, nationId);
            ps.executeUpdate();
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール名変更に失敗しました: " + e.getMessage());
         return "ロール名の変更に失敗しました。時間をおいて試してください。";
      }

      return null;
   }

   /**
    * ロールの優先度を変更する。大きいほど上位。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String setPriority(int nationId, String name, int priority) {
      String priorityError = this.validatePriority(priority);
      if (priorityError != null) {
         return priorityError;
      }

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         NationRole role = this.findRole(conn, nationId, name);
         if (role == null) {
            return "ロール「" + name + "」は存在しません。";
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nation_roles} SET priority = ? WHERE id = ? AND nation_id = ?"))) {
            ps.setInt(1, priority);
            ps.setInt(2, role.id());
            ps.setInt(3, nationId);
            ps.executeUpdate();
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール優先度変更に失敗しました: " + e.getMessage());
         return "優先度の変更に失敗しました。時間をおいて試してください。";
      }

      return null;
   }

   /**
    * ロールに権限を足す。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String addPerm(int nationId, String roleName, RolePermission perm) {
      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         NationRole role = this.findRole(conn, nationId, roleName);
         if (role == null) {
            return "ロール「" + roleName + "」は存在しません。";
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nation_roles} SET perms = perms | ? WHERE id = ? AND nation_id = ?"))) {
            ps.setLong(1, perm.mask());
            ps.setInt(2, role.id());
            ps.setInt(3, nationId);
            ps.executeUpdate();
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール権限追加に失敗しました: " + e.getMessage());
         return "権限の追加に失敗しました。時間をおいて試してください。";
      }

      this.invalidateNation(nationId);
      return null;
   }

   /**
    * ロールから権限を外す。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String removePerm(int nationId, String roleName, RolePermission perm) {
      // ビット反転は Java 側で行う。SQL の ~ は MySQL だと UNSIGNED になり、
      // BIGINT 列との AND で値が化けるため使わない。ALL_MASK ^ mask なら常に正の値。
      long keepMask = RolePermission.ALL_MASK ^ perm.mask();

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         NationRole role = this.findRole(conn, nationId, roleName);
         if (role == null) {
            return "ロール「" + roleName + "」は存在しません。";
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {nation_roles} SET perms = perms & ? WHERE id = ? AND nation_id = ?"))) {
            ps.setLong(1, keepMask);
            ps.setInt(2, role.id());
            ps.setInt(3, nationId);
            ps.executeUpdate();
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール権限削除に失敗しました: " + e.getMessage());
         return "権限の削除に失敗しました。時間をおいて試してください。";
      }

      this.invalidateNation(nationId);
      return null;
   }

   /**
    * 国民にロールを付ける。
    *
    * <p>WHERE に nation_id を含めるので、脱退済み・移籍済みの相手には0件更新になる。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String assignRole(int nationId, UUID target, String roleName) {
      NationRole role = this.getRole(nationId, roleName);
      if (role == null) {
         return "ロール「" + roleName + "」は存在しません。";
      }

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET role_id = ? WHERE uuid = ? AND nation_id = ?"));
      ) {
         ps.setInt(1, role.id());
         ps.setString(2, target.toString());
         ps.setInt(3, nationId);
         if (ps.executeUpdate() == 0) {
            return "そのプレイヤーはこの国家の国民ではありません。";
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール付与に失敗しました: " + e.getMessage());
         return "ロールの付与に失敗しました。時間をおいて試してください。";
      }

      this.invalidatePlayer(target);
      return null;
   }

   /**
    * 国民からロールを外して無役（role_id = -1）に戻す。
    *
    * @return 失敗理由の文言。成功なら null
    */
   public String unassignRole(int nationId, UUID target) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET role_id = -1 WHERE uuid = ? AND nation_id = ?"));
      ) {
         ps.setString(1, target.toString());
         ps.setInt(2, nationId);
         if (ps.executeUpdate() == 0) {
            return "そのプレイヤーはこの国家の国民ではありません。";
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール解除に失敗しました: " + e.getMessage());
         return "ロールの解除に失敗しました。時間をおいて試してください。";
      }

      this.invalidatePlayer(target);
      return null;
   }

   /**
    * プリセット3ロール（大臣90・騎士50・市民10）を作成する。
    * 既に同名のロールがある国では、その分だけスキップする。
    *
    * @return 作成・スキップの結果を表す文言。他の書き込み系と違い、成功でも null は返さない
    */
   public String createPresets(int nationId) {
      if (this.plugin.getNationManager().getNation(nationId) == null) {
         return "その国家は存在しません。";
      }

      List<String> created = new ArrayList<>();
      List<String> skipped = new ArrayList<>();

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         for (Preset preset : PRESETS) {
            if (this.findRole(conn, nationId, preset.name()) != null) {
               skipped.add(preset.name() + "（既存）");
            } else if (this.countRoles(conn, nationId) >= MAX_ROLES_PER_NATION) {
               skipped.add(preset.name() + "（上限）");
            } else {
               this.insertRole(conn, nationId, preset.name(), preset.priority(), preset.perms());
               created.add(preset.name());
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のプリセット作成に失敗しました: " + e.getMessage());
         return "プリセットの作成に失敗しました。時間をおいて試してください。";
      }

      if (created.isEmpty()) {
         return "作成できるプリセットはありませんでした。スキップ: " + String.join(", ", skipped);
      }

      String result = "プリセットロールを作成しました: " + String.join(", ", created);
      if (!skipped.isEmpty()) {
         result += "（スキップ: " + String.join(", ", skipped) + "）";
      }

      return result;
   }

   /** その国のロール一覧。毎回 DB を読む。優先度の降順（同値は作成順）。 */
   public List<NationRole> listRoles(int nationId) {
      List<NationRole> roles = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT id, nation_id, name, priority, perms FROM {nation_roles} WHERE nation_id = ? ORDER BY priority DESC, id ASC"));
      ) {
         ps.setInt(1, nationId);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            roles.add(this.readRole(rs));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール一覧の取得に失敗しました: " + e.getMessage());
      }

      return roles;
   }

   /** 名前でロールを引く。毎回 DB を読む。無ければ null。 */
   public NationRole getRole(int nationId, String name) {
      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         return this.findRole(conn, nationId, name);
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール取得に失敗しました: " + e.getMessage());
         return null;
      }
   }

   /**
    * ID でロールを引く。毎回 DB を読む。無ければ null。
    *
    * <p>他国のロールIDを渡しても WHERE の nation_id が弾くので null になる。
    * GUI が持ち回った ID から現在の名前を引き直すのに使う（変更系は名前で受けるため）。
    */
   public NationRole getRoleById(int nationId, int roleId) {
      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         return this.findRoleById(conn, nationId, roleId);
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール取得に失敗しました: " + e.getMessage());
         return null;
      }
   }

   /**
    * 国民のロール優先度。無役・孤児・非国民は 0。
    *
    * <p>代表はロールを持たないのでここでは 0 になる。序列比較で代表を特別扱いするのは
    * 呼び出し側の責務。
    */
   public int getRolePriority(int nationId, UUID member) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT r.priority FROM {player_stats} ps JOIN {nation_roles} r ON r.id = ps.role_id AND r.nation_id = ps.nation_id WHERE ps.uuid = ? AND ps.nation_id = ?")
         );
      ) {
         ps.setString(1, member.toString());
         ps.setInt(2, nationId);
         ResultSet rs = ps.executeQuery();
         if (rs.next()) {
            return rs.getInt(1);
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール優先度の取得に失敗しました: " + e.getMessage());
      }

      return 0;
   }

   /**
    * その国の割当（uuid → role_id）。毎回 DB を読む。無役（role_id = -1）は含めない。
    *
    * <p>人数分のクエリにならないよう1回で引く。読めなかったときは空の Map を返す
    * （null は返さない）。孤児（存在しないロールを指す role_id）もそのまま入るので、
    * 表示側はロール一覧に無い ID を無役として扱うこと。
    */
   public Map<UUID, Integer> getRoleAssignments(int nationId) {
      Map<UUID, Integer> assignments = new HashMap<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT uuid, role_id FROM {player_stats} WHERE nation_id = ? AND role_id != -1"));
      ) {
         ps.setInt(1, nationId);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            assignments.put(UUID.fromString(rs.getString("uuid")), rs.getInt("role_id"));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " のロール割当の取得に失敗しました: " + e.getMessage());
      }

      return assignments;
   }

   /** 1人分の権限キャッシュを捨てる。ロールの付け外し・加入脱退の後に呼ぶ。 */
   public void invalidatePlayer(UUID uuid) {
      this.cache.remove(uuid);
   }

   /** その国に属するプレイヤーの権限キャッシュを捨てる。ロールの権限変更・削除の後に呼ぶ。 */
   public void invalidateNation(int nationId) {
      this.cache.entrySet().removeIf(entry -> entry.getValue().nationId() == nationId);
   }

   /** 全キャッシュを捨てる。/n admin resync 用。 */
   public void clearCaches() {
      this.cache.clear();
   }

   /**
    * その国の孤児（存在しないロール・他国のロールを指す role_id）を無役に戻す。
    *
    * <p>UPDATE の JOIN は方言差があるので、照合は Java 側のループで行う。
    *
    * @return 直した行数
    */
   public int sweepOrphans(int nationId) {
      int fixed = 0;

      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         Set<Integer> validRoleIds = new HashSet<>();
         try (PreparedStatement ps = conn.prepareStatement(this.sql("SELECT id FROM {nation_roles} WHERE nation_id = ?"))) {
            ps.setInt(1, nationId);
            ResultSet rs = ps.executeQuery();

            while (rs.next()) {
               validRoleIds.add(rs.getInt(1));
            }
         }

         List<UUID> orphans = new ArrayList<>();
         try (PreparedStatement ps = conn.prepareStatement(this.sql("SELECT uuid, role_id FROM {player_stats} WHERE nation_id = ? AND role_id != -1"))) {
            ps.setInt(1, nationId);
            ResultSet rs = ps.executeQuery();

            while (rs.next()) {
               if (!validRoleIds.contains(rs.getInt("role_id"))) {
                  orphans.add(UUID.fromString(rs.getString("uuid")));
               }
            }
         }

         try (PreparedStatement ps = conn.prepareStatement(this.sql("UPDATE {player_stats} SET role_id = -1 WHERE uuid = ? AND nation_id = ?"))) {
            for (UUID orphan : orphans) {
               ps.setString(1, orphan.toString());
               ps.setInt(2, nationId);
               if (ps.executeUpdate() > 0) {
                  fixed++;
                  this.invalidatePlayer(orphan);
               }
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("国家 " + nationId + " の孤児ロールの掃除に失敗しました: " + e.getMessage());
      }

      return fixed;
   }

   /** 対象国の代表か。キャッシュ上の Nation を見るだけで DB には依らない。 */
   private boolean isLeader(UUID uuid, int nationId) {
      Nation n = this.plugin.getNationManager().getNation(nationId);
      return n != null && n.getLeaderUUID().equals(uuid);
   }

   /**
    * プレイヤーの所属国と実効権限を DB から読む。
    *
    * <p>JOIN 条件の {@code r.nation_id = ps.nation_id} が不変条件そのもの。
    * 行が無い・無役・ロール行が引けない（孤児）場合は DEFAULT_MEMBER_MASK に落とす。
    */
   private CachedPerms queryPerms(UUID uuid) throws SQLException {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT ps.nation_id, ps.role_id, r.perms FROM {player_stats} ps LEFT JOIN {nation_roles} r ON r.id = ps.role_id AND r.nation_id = ps.nation_id WHERE ps.uuid = ?")
         );
      ) {
         ps.setString(1, uuid.toString());
         ResultSet rs = ps.executeQuery();
         if (!rs.next()) {
            return new CachedPerms(-1, RolePermission.DEFAULT_MEMBER_MASK);
         }

         int nationId = rs.getInt(1);
         int roleId = rs.getInt(2);
         long perms = rs.getLong(3);
         boolean orphan = rs.wasNull();
         if (roleId == -1 || orphan) {
            return new CachedPerms(nationId, RolePermission.DEFAULT_MEMBER_MASK);
         }

         return new CachedPerms(nationId, perms);
      }
   }

   private NationRole findRole(Connection conn, int nationId, String name) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement(this.sql("SELECT id, nation_id, name, priority, perms FROM {nation_roles} WHERE nation_id = ? AND name = ?"))) {
         ps.setInt(1, nationId);
         ps.setString(2, name);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? this.readRole(rs) : null;
      }
   }

   private NationRole findRoleById(Connection conn, int nationId, int roleId) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement(this.sql("SELECT id, nation_id, name, priority, perms FROM {nation_roles} WHERE id = ? AND nation_id = ?"))) {
         ps.setInt(1, roleId);
         ps.setInt(2, nationId);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? this.readRole(rs) : null;
      }
   }

   private int countRoles(Connection conn, int nationId) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement(this.sql("SELECT COUNT(*) FROM {nation_roles} WHERE nation_id = ?"))) {
         ps.setInt(1, nationId);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? rs.getInt(1) : 0;
      }
   }

   private void insertRole(Connection conn, int nationId, String name, int priority, long perms) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement(this.sql("INSERT INTO {nation_roles} (nation_id, name, priority, perms, created_at) VALUES (?,?,?,?,?)"))) {
         ps.setInt(1, nationId);
         ps.setString(2, name);
         ps.setInt(3, priority);
         ps.setLong(4, perms);
         ps.setString(5, LocalDateTime.now().toString());
         ps.executeUpdate();
      }
   }

   private NationRole readRole(ResultSet rs) throws SQLException {
      return new NationRole(rs.getInt("id"), rs.getInt("nation_id"), rs.getString("name"), rs.getInt("priority"), rs.getLong("perms"));
   }

   /** ロール名の検査。1〜16文字・空白禁止。問題が無ければ null。 */
   private String validateName(String name) {
      if (name == null || name.isEmpty()) {
         return "ロール名を入力してください。";
      }

      if (name.length() > NAME_MAX_LENGTH) {
         return "ロール名は" + NAME_MAX_LENGTH + "文字以内にしてください。";
      }

      for (int i = 0; i < name.length(); i++) {
         if (Character.isWhitespace(name.charAt(i))) {
            return "ロール名に空白は使えません。";
         }
      }

      return null;
   }

   /** 優先度の検査。0〜999。問題が無ければ null。 */
   private String validatePriority(int priority) {
      if (priority < PRIORITY_MIN || priority > PRIORITY_MAX) {
         return "優先度は " + PRIORITY_MIN + "〜" + PRIORITY_MAX + " で指定してください。";
      }

      return null;
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{nation_roles}</code> のように波括弧で書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}
