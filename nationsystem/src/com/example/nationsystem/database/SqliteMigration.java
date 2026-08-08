package com.example.nationsystem.database;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * 既存の {@code plugins/NationSystem/database.db}（SQLite）の中身を MySQL へ1回だけ移す。
 *
 * <h2>いつ走るか</h2>
 * <p>{@code database.type: mysql} かつ {@code database.mysql.migrate-from-sqlite: true} で、
 * かつ database.db が実在するときの起動時に1回だけ。
 *
 * <h2>二重移行をどう防ぐか</h2>
 * <p>フラグは <b>MySQL 側</b>の {@code migration_state} に置く。hub / main / sigen の3台が
 * 同時に起動しても、行の作成に成功した1台だけが移行を行う（主キー衝突で他は降りる）。
 * SQLite 側にフラグを置くとサーバーごとに1回ずつ走ってしまい、id が振り直されて
 * 領土と国の対応が壊れる。
 *
 * <h2>失敗したらどうなるか</h2>
 * <p>途中で失敗したらフラグの行を消して終わる。次回起動でもう一度最初からやり直せる。
 * 書き込みは全て {@code INSERT IGNORE} なので、途中まで入った状態から再実行しても重複しない。
 * <b>SQLite 側は読むだけで、database.db は消さない。</b>戻したくなったら
 * {@code database.type} を sqlite に戻せばそのまま元のデータで動く。
 */
class SqliteMigration {
   /** 移行済みフラグのキー。 */
   private static final String KEY = "sqlite_to_mysql";

   /**
    * 移す表と列。
    *
    * <p>id をそのまま持っていく。territory / alliance_members / player_stats は
    * nations.id を参照しているので、振り直すと対応が壊れる。
    * MySQL の AUTO_INCREMENT は明示的な id を入れると自動で採番位置を後ろへ動かす。
    */
   private static final String[][] TABLES = {
      {"nations", "id", "name", "leader_uuid", "created_at", "level", "core_world", "core_x", "core_y", "core_z",
         "treasury_type", "parent_nation_id", "balance", "debt", "war_wins", "colonized_at", "immune_until", "cap_warn_since"},
      {"territory", "world", "chunk_x", "chunk_z", "nation_id"},
      {"player_stats", "uuid", "escape_count", "extra_bounty", "nation_id", "contribution", "role_id"},
      {"alliances", "id", "name", "leader_nation_id", "created_at"},
      {"alliance_members", "nation_id", "alliance_id"},
      {"pending_treaties", "winner_id", "loser_id"},
      {"nation_logs", "id", "nation_id", "log_type", "content", "timestamp"},
      {"nation_roles", "id", "nation_id", "name", "priority", "perms", "created_at"},
   };

   private final DatabaseManager db;
   private final Logger logger;

   SqliteMigration(DatabaseManager db, Logger logger) {
      this.db = db;
      this.logger = logger;
   }

   void runIfNeeded(String dataFolderPath, FileConfiguration config) {
      if (config != null && !config.getBoolean("database.mysql.migrate-from-sqlite", true)) {
         return;
      }

      File dbFile = new File(dataFolderPath, "database.db");
      if (!dbFile.isFile()) {
         return;
      }

      if (!this.claim()) {
         return;
      }

      try {
         this.copyAll(dbFile);
         this.markDone();
      } catch (SQLException | RuntimeException e) {
         this.release();
         this.logger.severe("SQLite から MySQL への移行に失敗しました。次回の起動でやり直します: " + e.getMessage());
      }
   }

   /**
    * 移行を自分が行うと宣言する。
    *
    * @return 自分が行うなら true。既に済んでいる／他の誰かが持っているなら false
    */
   private boolean claim() {
      String insert = this.db.sql("INSERT INTO {migration_state} (migration_key, done, note) VALUES (?, 0, ?)");

      try (Connection conn = this.db.getConnection(); PreparedStatement ps = conn.prepareStatement(insert)) {
         ps.setString(1, KEY);
         ps.setString(2, "database.db から移行中");
         ps.executeUpdate();
         return true;
      } catch (SQLException e) {
         // 行が既にある＝他の誰かが持っている。done を見て状況を出す。
         return !this.reportExisting();
      }
   }

   /** @return 既存の行を確認できたら true（＝自分は移行しない） */
   private boolean reportExisting() {
      String select = this.db.sql("SELECT done FROM {migration_state} WHERE migration_key = ?");

      try (Connection conn = this.db.getConnection(); PreparedStatement ps = conn.prepareStatement(select)) {
         ps.setString(1, KEY);
         try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
               // 行が無いのに INSERT が失敗した。原因が分からないので触らない。
               this.logger.warning("移行フラグを確認できませんでした。今回の移行は行いません。");
               return true;
            }

            if (rs.getInt("done") == 0) {
               this.logger.warning(
                  "SQLite からの移行が未完了のまま残っています（他のサーバーが実行中か、前回が中断しました）。"
                     + " 今回は移行しません。中断が原因の場合は " + this.db.table("migration_state")
                     + " の '" + KEY + "' の行を消してから起動し直してください。"
               );
            }

            return true;
         }
      } catch (SQLException e) {
         this.logger.warning("移行フラグの確認に失敗しました。今回の移行は行いません: " + e.getMessage());
         return true;
      }
   }

   private void markDone() {
      String update = this.db.sql("UPDATE {migration_state} SET done = 1, note = ? WHERE migration_key = ?");

      try (Connection conn = this.db.getConnection(); PreparedStatement ps = conn.prepareStatement(update)) {
         ps.setString(1, "database.db から移行済み");
         ps.setString(2, KEY);
         ps.executeUpdate();
      } catch (SQLException e) {
         // ここで落ちると次回また移行が走るが、INSERT IGNORE なので二重には入らない。
         this.logger.warning("移行完了の記録に失敗しました: " + e.getMessage());
      }
   }

   private void release() {
      String delete = this.db.sql("DELETE FROM {migration_state} WHERE migration_key = ?");

      try (Connection conn = this.db.getConnection(); PreparedStatement ps = conn.prepareStatement(delete)) {
         ps.setString(1, KEY);
         ps.executeUpdate();
      } catch (SQLException e) {
         this.logger.warning("移行フラグの解除に失敗しました。次回の起動では移行が走りません: " + e.getMessage());
      }
   }

   private void copyAll(File dbFile) throws SQLException {
      try {
         // Paper が同梱している。無い環境では下の getConnection が失敗するので、ここでは黙って進む。
         Class.forName("org.sqlite.JDBC");
      } catch (ClassNotFoundException ignored) {
         // DriverManager が解決できることもあるため、ここでは止めない。
      }

      this.logger.info("SQLite（" + dbFile.getName() + "）から MySQL への移行を開始します。");

      try (
         Connection source = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
         Connection target = this.db.getConnection();
      ) {
         for (String[] spec : TABLES) {
            String table = spec[0];
            List<String> wanted = new ArrayList<>();
            for (int i = 1; i < spec.length; i++) {
               wanted.add(spec[i]);
            }

            int moved = this.copyTable(source, target, table, wanted);
            this.logger.info("  " + table + ": " + moved + " 件");
         }
      }

      this.logger.info("移行が完了しました。database.db はそのまま残してあります（消していません）。");
   }

   /**
    * 1つの表を移す。
    *
    * @param wanted 移したい列。<b>SQLite 側に実在する列だけ</b>を使う。
    *               古いビルドが作った database.db には後から増えた列が無いことがあり、
    *               その列を SELECT すると表ごと移せなくなる
    * @return 実際に入った行数
    */
   private int copyTable(Connection source, Connection target, String table, List<String> wanted) throws SQLException {
      Set<String> present = columnsOf(source, table);
      if (present.isEmpty()) {
         // 表そのものが無い。空の database.db や、その機能を使っていないサーバー。
         return 0;
      }

      List<String> columns = new ArrayList<>();
      for (String column : wanted) {
         if (present.contains(column.toLowerCase())) {
            columns.add(column);
         }
      }

      if (columns.isEmpty()) {
         return 0;
      }

      String selectSql = "SELECT " + String.join(", ", columns) + " FROM " + table;
      String insertSql = "INSERT IGNORE INTO " + this.db.table(table) + " (" + String.join(", ", columns) + ") VALUES ("
         + "?,".repeat(columns.size() - 1) + "?)";

      int inserted = 0;
      boolean autoCommit = target.getAutoCommit();
      target.setAutoCommit(false);

      try (
         Statement select = source.createStatement();
         ResultSet rs = select.executeQuery(selectSql);
         PreparedStatement insert = target.prepareStatement(insertSql);
      ) {
         int pending = 0;
         while (rs.next()) {
            for (int i = 0; i < columns.size(); i++) {
               insert.setObject(i + 1, rs.getObject(i + 1));
            }

            insert.addBatch();
            pending++;

            if (pending >= 500) {
               inserted += count(insert.executeBatch());
               pending = 0;
            }
         }

         if (pending > 0) {
            inserted += count(insert.executeBatch());
         }

         target.commit();
      } catch (SQLException e) {
         target.rollback();
         throw e;
      } finally {
         target.setAutoCommit(autoCommit);
      }

      return inserted;
   }

   /** {@code INSERT IGNORE} は重複を弾いたぶん 0 を返す。実際に入った件数だけ数える。 */
   private static int count(int[] results) {
      int total = 0;
      for (int result : results) {
         if (result > 0) {
            total += result;
         }
      }

      return total;
   }

   /** 列名（小文字）の集合。表が無ければ空。 */
   private static Set<String> columnsOf(Connection sqlite, String table) {
      Set<String> columns = new LinkedHashSet<>();

      try (Statement stmt = sqlite.createStatement(); ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
         while (rs.next()) {
            String name = rs.getString("name");
            if (name != null) {
               columns.add(name.toLowerCase());
            }
         }
      } catch (SQLException ignored) {
         // 表が無い場合もここに来る。空を返せば呼び出し側が飛ばす。
      }

      return columns;
   }
}
