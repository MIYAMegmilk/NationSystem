package com.example.nationsystem.database;

import com.yourserver.nationsystem.libs.hikari.HikariConfig;
import com.yourserver.nationsystem.libs.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;

/**
 * SQLite（{@code plugins/NationSystem/database.db}）への接続を HikariCP 経由で提供する。
 *
 * <p><b>SQLite は書き込みを同時に1本しか通さない。</b>プールは10接続あるので、
 * 複数スレッドから書きに行くと待たされた側が {@code SQLITE_BUSY} で即座に失敗する。
 * そこで
 *
 * <ul>
 *   <li>{@code journal_mode = WAL} … 書き込み中でも読み取りが止まらない</li>
 *   <li>{@code busy_timeout} … ロック待ちで即エラーにせず、指定ミリ秒まで待つ</li>
 * </ul>
 *
 * を設定している。
 *
 * <p><b>プールサイズは意図的に変更していない。</b>1にすれば完全に直列化できるが、
 * 接続を1本掴んだまま別の Manager のメソッド（そこでもう1本取る）を呼ぶ箇所があると
 * 自分自身を待ってデッドロックする。呼び出し関係を全部洗うまでは、待たせて解決する
 * WAL + busy_timeout のほうが安全。
 */
public class DatabaseManager {
   /** ロック待ちの上限。これを超えたら SQLITE_BUSY を返す。 */
   private static final int BUSY_TIMEOUT_MILLIS = 5000;

   private HikariDataSource dataSource;
   private Logger logger;

   public void setup(String path, Logger logger) {
      this.logger = logger;

      HikariConfig config = new HikariConfig();
      config.setJdbcUrl("jdbc:sqlite:" + path + "/database.db");
      config.setDriverClassName("org.sqlite.JDBC");
      config.setPoolName("NationSystemPool");
      config.setMaximumPoolSize(10);
      // プールが新しい接続を作るたびに実行される。busy_timeout は接続ごとの設定なので毎回要る。
      config.setConnectionInitSql("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MILLIS);
      this.dataSource = new HikariDataSource(config);

      this.enableWriteAheadLog();
      this.createTables();
      this.updateDatabaseSchema();
   }

   /**
    * WAL を有効にする。
    *
    * <p>journal_mode はデータベースファイル自身に記録されるので、一度設定すれば
    * 以後の接続にも効く（接続ごとに張り直す必要はない）。
    */
   private void enableWriteAheadLog() {
      try (
         Connection conn = this.dataSource.getConnection();
         Statement stmt = conn.createStatement();
         ResultSet rs = stmt.executeQuery("PRAGMA journal_mode = WAL");
      ) {
         String mode = rs.next() ? rs.getString(1) : "(応答なし)";
         if (!"wal".equalsIgnoreCase(mode)) {
            // 共有ストレージなど WAL を張れない環境では delete のままになる。動作はするので警告に留める。
            this.warn("journal_mode を WAL にできませんでした（現在: " + mode + "）。同時アクセス時に SQLITE_BUSY が出やすくなります。", null);
         }
      } catch (SQLException e) {
         this.warn("journal_mode の設定に失敗しました", e);
      }
   }

   private void createTables() {
      try (
         Connection conn = this.dataSource.getConnection();
         Statement stmt = conn.createStatement();
      ) {
         stmt.execute(
            "CREATE TABLE IF NOT EXISTS nations (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, leader_uuid TEXT, created_at TEXT, level INTEGER DEFAULT 1, core_world TEXT, core_x INTEGER, core_y INTEGER, core_z INTEGER, treasury_type TEXT DEFAULT 'LEADER', parent_nation_id INTEGER DEFAULT -1, balance REAL DEFAULT 0, debt REAL DEFAULT 0, war_wins INTEGER DEFAULT 0, colonized_at TEXT, immune_until TEXT, cap_warn_since TEXT)"
         );
         stmt.execute(
            "CREATE TABLE IF NOT EXISTS territory (world TEXT, chunk_x INTEGER, chunk_z INTEGER, nation_id INTEGER, PRIMARY KEY(world, chunk_x, chunk_z))"
         );
         stmt.execute(
            "CREATE TABLE IF NOT EXISTS player_stats (uuid TEXT PRIMARY KEY, escape_count INTEGER DEFAULT 0, extra_bounty REAL DEFAULT 0, nation_id INTEGER DEFAULT -1, contribution REAL DEFAULT 0)"
         );
         stmt.execute(
            "CREATE TABLE IF NOT EXISTS alliances (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, leader_nation_id INTEGER, created_at TEXT)"
         );
         stmt.execute("CREATE TABLE IF NOT EXISTS alliance_members (nation_id INTEGER PRIMARY KEY, alliance_id INTEGER)");
         stmt.execute("CREATE TABLE IF NOT EXISTS pending_treaties (winner_id INTEGER PRIMARY KEY, loser_id INTEGER)");
         stmt.execute(
            "CREATE TABLE IF NOT EXISTS nation_logs (id INTEGER PRIMARY KEY AUTOINCREMENT, nation_id INTEGER, log_type TEXT, content TEXT, timestamp TEXT)"
         );
      } catch (SQLException e) {
         this.warn("テーブルの作成に失敗しました", e);
      }
   }

   private void updateDatabaseSchema() {
      try (
         Connection conn = this.dataSource.getConnection();
         Statement stmt = conn.createStatement();
      ) {
         // 既にある列への ALTER は "duplicate column name" で失敗する。それが正常系なので握り潰す。
         this.addColumnIfMissing(stmt, "nations", "parent_nation_id INTEGER DEFAULT -1");
         this.addColumnIfMissing(stmt, "player_stats", "nation_id INTEGER DEFAULT -1");
         this.addColumnIfMissing(stmt, "nations", "balance REAL DEFAULT 0");
         this.addColumnIfMissing(stmt, "nations", "debt REAL DEFAULT 0");
         this.addColumnIfMissing(stmt, "nations", "war_wins INTEGER DEFAULT 0");
         this.addColumnIfMissing(stmt, "nations", "colonized_at TEXT");
         this.addColumnIfMissing(stmt, "nations", "immune_until TEXT");
         this.addColumnIfMissing(stmt, "player_stats", "contribution REAL DEFAULT 0");
         this.addColumnIfMissing(stmt, "nations", "cap_warn_since TEXT");
      } catch (SQLException e) {
         this.warn("スキーマの更新に失敗しました", e);
      }
   }

   private void addColumnIfMissing(Statement stmt, String table, String columnDdl) {
      try {
         stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + columnDdl);
      } catch (SQLException ignored) {
         // 既に列がある場合。想定内なので何もしない。
      }
   }

   public Connection getConnection() throws SQLException {
      return this.dataSource.getConnection();
   }

   /**
    * 複数の文をひとまとまりで実行する。
    *
    * <p>途中で例外が出たら全部取り消す。国家の作成・削除のように複数テーブルへ書く操作を
    * 素で流すと、サーバーが落ちたときに中途半端な状態（国は消えたが国民の所属は残っている等）が
    * できる。
    *
    * @return 成功したら true。失敗したらロールバックして false
    */
   public boolean inTransaction(String what, TransactionBody body) {
      Connection conn = null;

      try {
         conn = this.dataSource.getConnection();
         conn.setAutoCommit(false);

         try {
            body.run(conn);
            conn.commit();
            return true;
         } catch (SQLException | RuntimeException e) {
            try {
               conn.rollback();
            } catch (SQLException rollbackFailure) {
               this.warn(what + ": ロールバックにも失敗しました", rollbackFailure);
            }

            this.warn(what + ": 取り消しました", e);
            return false;
         }
      } catch (SQLException e) {
         this.warn(what + ": 接続を取得できませんでした", e);
         return false;
      } finally {
         if (conn != null) {
            try {
               // プールへ返す前に既定へ戻す。戻し忘れると次の借り手が手動コミットのまま使うことになる。
               conn.setAutoCommit(true);
            } catch (SQLException ignored) {
               // 閉じるので実害は無い。
            }

            try {
               conn.close();
            } catch (SQLException e) {
               this.warn(what + ": 接続のクローズに失敗しました", e);
            }
         }
      }
   }

   public void close() {
      if (this.dataSource != null) {
         this.dataSource.close();
      }
   }

   /**
    * 失敗を必ず記録する。
    *
    * <p>元の実装は {@code printStackTrace()} で、書き込みが落ちても誰も気づけなかった。
    */
   private void warn(String message, Throwable cause) {
      String text = "DatabaseManager: " + message + (cause != null ? " (" + cause.getMessage() + ")" : "");

      if (this.logger != null) {
         this.logger.warning(text);
      } else {
         // setup 前に呼ばれた場合の保険。
         System.err.println("[NationSystem] " + text);
      }
   }

   /** {@link #inTransaction} に渡す処理。 */
   @FunctionalInterface
   public interface TransactionBody {
      void run(Connection conn) throws SQLException;
   }
}
