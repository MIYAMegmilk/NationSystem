package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Chunk;

/**
 * チャンクの領有を管理する。
 *
 * <p>DB（{@code territory} テーブル）とメモリキャッシュの二重持ちで、参照はすべてキャッシュから返す。
 * キーは {@code "<world>,<chunkX>,<chunkZ>"}。
 */
public class TerritoryManager {
   private final NationPlugin plugin;
   private final Map<String, Integer> cache = new HashMap<>();
   /**
    * 戦利領土（{@code source='SPOILS'}）のキー集合。{@link #cache} の部分集合。
    *
    * <p>戦利領土は領土上限の<b>別枠</b>で、{@link #getChunkCount}（上限判定に使う数）には
    * 入れない。unclaim すると権利ごと消え、以後そのチャンクは通常の claim 扱いに戻る。
    */
   private final Set<String> spoils = new HashSet<>();

   public TerritoryManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   /** SQL を接続先の方言へ直す。テーブル名は <code>{territory}</code> のように書く。 */
   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }

   private void load() {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
         ResultSet rs = stmt.executeQuery(this.sql("SELECT world, chunk_x, chunk_z, nation_id, source FROM {territory}"));
      ) {
         while (rs.next()) {
            String key = key(rs.getString("world"), rs.getInt("chunk_x"), rs.getInt("chunk_z"));
            this.cache.put(key, rs.getInt("nation_id"));
            if ("SPOILS".equals(rs.getString("source"))) {
               this.spoils.add(key);
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().severe("領土の読み込みに失敗しました。全チャンクが荒野として扱われます: " + e.getMessage());
      }
   }

   /**
    * /n admin resync 用。キャッシュを DB から引き直す。
    *
    * <p>読み直しに失敗した場合は起動時の {@link #load()} 失敗時と同じで、
    * キャッシュが空（全チャンクが荒野扱い）になり severe ログが出る。
    * その場合はもう一度 resync すればよい。
    */
   public void reload() {
      this.cache.clear();
      this.spoils.clear();
      this.load();
   }

   private static String key(String world, int cx, int cz) {
      return world + "," + cx + "," + cz;
   }

   /**
    * チャンクを領有する。
    * <b>他国が既に領有しているチャンクは奪わない</b>（奪えると建国し直すだけで他国の土地を
    * 乗っ取れてしまう）。奪わなかった場合は false を返す。
    */
   public boolean claimChunk(int id, Chunk c) {
      return this.claimChunk(id, c.getWorld().getName(), c.getX(), c.getZ());
   }

   /**
    * チャンクを領有する（ワールド名と座標を直接指定する版）。
    *
    * <p>{@link Chunk} を受け取る版と違い、<b>チャンクを読み込まない</b>。
    * 一括処理でここを通すと未読込チャンクを大量に生成してしまうため、座標だけで済む場合はこちらを使う。
    */
   public boolean claimChunk(int id, String world, int cx, int cz) {
      String key = key(world, cx, cz);
      Integer current = this.cache.get(key);
      if (current != null && current != id) {
         return false;
      }

      if (current != null) {
         // 既に自国の領土。書き直すと source 列が既定の 'CLAIM' へ戻り、
         // 戦利領土（SPOILS）が通常領土に化けるので、DB には触らない。
         return true;
      }

      this.cache.put(key, id);
      // 荒野からの新規取得は通常領土。unclaim 済みの旧戦利チャンクが残っていても権利は復活しない
      this.spoils.remove(key);

      // territory には主キー以外の列（source / war_id）が増えた。従来の INSERT OR REPLACE は
      // MySQL で REPLACE INTO（= DELETE + INSERT）になり、追加列が既定値へ巻き戻る。
      // nation_id だけを更新する upsert に変えるが、DatabaseManager.sql() は SET 句の
      // excluded.列 / VALUES(列) を書き換えないので、ここは方言ごとに文を分ける。
      String upsert = this.plugin.getDatabaseManager().isMysql()
         ? "INSERT INTO {territory} (world, chunk_x, chunk_z, nation_id) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE nation_id = VALUES(nation_id)"
         : "INSERT INTO {territory} (world, chunk_x, chunk_z, nation_id) VALUES (?,?,?,?) ON CONFLICT(world, chunk_x, chunk_z) DO UPDATE SET nation_id = excluded.nation_id";

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(upsert));
      ) {
         ps.setString(1, world);
         ps.setInt(2, cx);
         ps.setInt(3, cz);
         ps.setInt(4, id);
         ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("領土の保存に失敗しました (" + key + " -> " + id + "): " + e.getMessage());
      }

      return true;
   }

   /**
    * チャンクの領有を手放す。
    *
    * <p>自国が持っていないチャンクは触らない（他国の領土を消せてしまうため）。
    *
    * @return 手放したら true。そもそも自国の領土でなければ false
    */
   public boolean unclaimChunk(int nationId, String world, int cx, int cz) {
      String key = key(world, cx, cz);
      Integer current = this.cache.get(key);
      if (current == null || current != nationId) {
         return false;
      }

      this.cache.remove(key);
      // 戦利領土は unclaim した時点で権利消滅（確定版 §1-5）。再取得するなら通常の claim になる
      this.spoils.remove(key);

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {territory} WHERE world = ? AND chunk_x = ? AND chunk_z = ?"));
      ) {
         ps.setString(1, world);
         ps.setInt(2, cx);
         ps.setInt(3, cz);
         ps.executeUpdate();
      } catch (SQLException e) {
         // キャッシュからは消えているので、再起動すると復活する。気づけるように severe で残す。
         this.plugin.getLogger().severe("領土の削除に失敗しました (" + key + ")。再起動すると復活します: " + e.getMessage());
      }

      return true;
   }

   public void removeTerritory(int nationId) {
      try (Connection conn = this.plugin.getDatabaseManager().getConnection()) {
         this.deleteTerritoryOf(conn, nationId);
      } catch (SQLException e) {
         this.plugin.getLogger().severe("国家 " + nationId + " の領土削除に失敗しました: " + e.getMessage());
         return;
      }

      this.forgetTerritoryOf(nationId);
   }

   /**
    * その国の領土を DB から消す。<b>キャッシュには触らない。</b>
    *
    * <p>呼び出し側のトランザクションに相乗りするための形。コミットが確定してから
    * {@link #forgetTerritoryOf} でキャッシュを合わせること。
    */
   public void deleteTerritoryOf(Connection conn, int nationId) throws SQLException {
      try (PreparedStatement ps = conn.prepareStatement(this.sql("DELETE FROM {territory} WHERE nation_id = ?"))) {
         ps.setInt(1, nationId);
         ps.executeUpdate();
      }
   }

   /** その国の領土をキャッシュから落とす。DB には触らない。 */
   public void forgetTerritoryOf(int nationId) {
      this.cache.entrySet().removeIf(entry -> {
         if (entry.getValue() != null && entry.getValue() == nationId) {
            this.spoils.remove(entry.getKey());
            return true;
         }

         return false;
      });
   }

   public Integer getNationAt(Chunk c) {
      return this.getNationAt(c.getWorld().getName(), c.getX(), c.getZ());
   }

   public Integer getNationAt(String world, int cx, int cz) {
      return this.cache.get(key(world, cx, cz));
   }

   /**
    * その国が領有している<b>通常領土（source='CLAIM'）</b>のチャンク数。
    *
    * <p>領土上限（{@code levels.<lv>.max-chunks}）と比べる数はこれ。戦利領土（SPOILS）は
    * 上限の別枠なので入れない（確定版 §1-5）。既存の呼び出し箇所（claim の上限判定・
    * 「x / 上限」の表示）はすべて上限との比較なので、この定義のままでよい。
    * 全領土数が欲しいときは {@link #getTotalChunkCount} を使う。
    */
   public int getChunkCount(int nationId) {
      int count = 0;

      for (Map.Entry<String, Integer> entry : this.cache.entrySet()) {
         Integer id = entry.getValue();
         if (id != null && id == nationId && !this.spoils.contains(entry.getKey())) {
            count++;
         }
      }

      return count;
   }

   /** その国が持つ戦利領土（source='SPOILS'）のチャンク数。領土上限の別枠。 */
   public int getSpoilsChunkCount(int nationId) {
      int count = 0;

      for (String key : this.spoils) {
         Integer id = this.cache.get(key);
         if (id != null && id == nationId) {
            count++;
         }
      }

      return count;
   }

   /** その国が領有している全チャンク数（通常領土＋戦利領土）。 */
   public int getTotalChunkCount(int nationId) {
      int count = 0;

      for (Integer id : this.cache.values()) {
         if (id != null && id == nationId) {
            count++;
         }
      }

      return count;
   }

   /**
    * その国が領有しているチャンクのキー集合。
    *
    * <p>連結判定に使う。1国あたり最大でも数百チャンクなので、都度作り直して問題ない。
    */
   public Set<String> getChunkKeys(int nationId) {
      Set<String> keys = new HashSet<>();

      for (Map.Entry<String, Integer> entry : this.cache.entrySet()) {
         Integer id = entry.getValue();
         if (id != null && id == nationId) {
            keys.add(entry.getKey());
         }
      }

      return keys;
   }

   /**
    * そのチャンクが、同じワールドにある自国領土と辺で接しているか。
    *
    * <p>斜めは接触とみなさない（斜めを許すと、細い線で他国を囲えてしまう）。
    */
   public boolean isAdjacentToNation(int nationId, String world, int cx, int cz) {
      return this.isOwnedBy(nationId, world, cx + 1, cz)
         || this.isOwnedBy(nationId, world, cx - 1, cz)
         || this.isOwnedBy(nationId, world, cx, cz + 1)
         || this.isOwnedBy(nationId, world, cx, cz - 1);
   }

   private boolean isOwnedBy(int nationId, String world, int cx, int cz) {
      Integer owner = this.cache.get(key(world, cx, cz));
      return owner != null && owner == nationId;
   }

   /**
    * 起点チャンクから、辺で繋がった自国領土だけをたどって到達できるチャンクの集合。
    *
    * @param exclude ここに一致するキーは「もう自国領土ではない」ものとして扱う。null 可
    */
   public Set<String> collectConnected(int nationId, String world, int startX, int startZ, String exclude) {
      Set<String> visited = new HashSet<>();
      String start = key(world, startX, startZ);
      if (start.equals(exclude) || !this.isOwnedBy(nationId, world, startX, startZ)) {
         return visited;
      }

      Deque<int[]> queue = new ArrayDeque<>();
      queue.add(new int[]{startX, startZ});
      visited.add(start);

      while (!queue.isEmpty()) {
         int[] at = queue.poll();
         int[][] neighbours = {{at[0] + 1, at[1]}, {at[0] - 1, at[1]}, {at[0], at[1] + 1}, {at[0], at[1] - 1}};

         for (int[] n : neighbours) {
            String nk = key(world, n[0], n[1]);
            if (visited.contains(nk) || nk.equals(exclude) || !this.isOwnedBy(nationId, world, n[0], n[1])) {
               continue;
            }

            visited.add(nk);
            queue.add(n);
         }
      }

      return visited;
   }

   /**
    * 終戦時の戦利移転。CAPTURED チャンクを敗戦国から勝者へ {@code source='SPOILS'} で移す。
    *
    * <p>終戦フックは全サーバーで発火するが、DB の UPDATE に
    * {@code AND nation_id = 移転元} の条件を付けてあるので、移転を確定できるのは1台だけ。
    * 影響行数 0 のサーバーは「別サーバーが先に確定させた」場合に限り、キャッシュだけを
    * DB へ合わせる（3台の表示ずれ防止）。
    *
    * <p>TERRITORY_TRANSFER は revert の根拠になる台帳なので、{@code features.war-logging} に
    * かかわらず<b>同期で必ず記録する</b>（detail に移転前の nation_id を含める。確定版 §3）。
    *
    * <p>ワールドは受け取らず、移転元の国がそのチャンク座標を領有しているワールドを
    * キャッシュから引く（領土はコアのあるワールドにしか作れないため実質一意。
    * 万一複数ワールドで同座標を領有していたら曖昧としてスキップし、警告を残す）。
    *
    * @param warId        この移転の根拠になる戦争 ID（{@code war_id} 列と台帳に残す）
    * @param fromNationId 移転元（敗戦国）
    * @param toNationId   移転先（勝者）
    * @param chunks       各要素は {@code {chunkX, chunkZ}}
    * @return 実際に移転できたチャンク数
    */
   public int transferAsSpoils(int warId, int fromNationId, int toNationId, List<long[]> chunks) {
      if (chunks == null || chunks.isEmpty() || fromNationId == toNationId) {
         return 0;
      }

      // 移転元の (cx,cz) → ワールド。複数ワールドで同座標を持っていたら曖昧マーカーを入れる
      Map<String, String> worldByChunk = new HashMap<>();

      for (Map.Entry<String, Integer> entry : this.cache.entrySet()) {
         Integer id = entry.getValue();
         if (id == null || id != fromNationId) {
            continue;
         }

         String[] parts = entry.getKey().split(",");
         String coordKey = parts[1] + "," + parts[2];
         worldByChunk.put(coordKey, worldByChunk.containsKey(coordKey) ? null : parts[0]);
      }

      int moved = 0;

      for (long[] c : chunks) {
         int cx = (int)c[0];
         int cz = (int)c[1];
         String world = worldByChunk.get(cx + "," + cz);
         if (world == null) {
            this.plugin
               .getLogger()
               .warning("戦利移転をスキップしました (war=" + warId + " chunk=" + cx + "," + cz + "): 移転元の領有ワールドを特定できません。");
            continue;
         }

         String key = key(world, cx, cz);
         int rows = this.executeTransfer(warId, fromNationId, toNationId, world, cx, cz);
         if (rows == 1) {
            this.cache.put(key, toNationId);
            this.spoils.add(key);
            moved++;
            String detail = "{\"world\":\"" + world + "\",\"chunk_x\":" + cx + ",\"chunk_z\":" + cz
               + ",\"from\":" + fromNationId + ",\"to\":" + toNationId + ",\"source\":\"SPOILS\"}";
            WarManager warManager = this.plugin.getWarManager();
            if (warManager != null) {
               warManager.getEventLog().record(warId, "TERRITORY_TRANSFER", null, detail, true);
            }
         } else if (rows == 0 && this.queryOwner(world, cx, cz, toNationId)) {
            // 別サーバーが先に移転を確定させた。台帳はそちらが書いたので、こちらはキャッシュ合わせだけ
            this.cache.put(key, toNationId);
            this.spoils.add(key);
         }
      }

      return moved;
   }

   /** 戦利移転の UPDATE 1件。影響行数を返す（失敗は -1）。 */
   private int executeTransfer(int warId, int fromNationId, int toNationId, String world, int cx, int cz) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "UPDATE {territory} SET nation_id = ?, source = 'SPOILS', war_id = ? WHERE world = ? AND chunk_x = ? AND chunk_z = ? AND nation_id = ?"
            )
         );
      ) {
         ps.setInt(1, toNationId);
         ps.setInt(2, warId);
         ps.setString(3, world);
         ps.setInt(4, cx);
         ps.setInt(5, cz);
         ps.setInt(6, fromNationId);
         return ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().severe("戦利移転に失敗しました (war=" + warId + " " + world + "," + cx + "," + cz + "): " + e.getMessage());
         return -1;
      }
   }

   /** DB 上の現在の領有国が expected か。移転の負け側がキャッシュを合わせてよいかの確認用。 */
   private boolean queryOwner(String world, int cx, int cz, int expected) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT nation_id FROM {territory} WHERE world = ? AND chunk_x = ? AND chunk_z = ?"));
      ) {
         ps.setString(1, world);
         ps.setInt(2, cx);
         ps.setInt(3, cz);
         ResultSet rs = ps.executeQuery();
         return rs.next() && rs.getInt("nation_id") == expected;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("領有国の確認に失敗しました (" + world + "," + cx + "," + cz + "): " + e.getMessage());
         return false;
      }
   }
}
