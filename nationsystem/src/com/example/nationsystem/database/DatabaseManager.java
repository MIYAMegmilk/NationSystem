package com.example.nationsystem.database;

import com.yourserver.nationsystem.libs.hikari.HikariConfig;
import com.yourserver.nationsystem.libs.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * データベースへの接続を HikariCP 経由で提供する。
 *
 * <h2>保存先は config の {@code database.type} で決まる</h2>
 * <ul>
 *   <li>{@code sqlite} … {@code plugins/NationSystem/database.db}（従来どおり・既定）</li>
 *   <li>{@code mysql}  … 共有 MySQL。hub / main / sigen の3台が同じデータを見る</li>
 * </ul>
 *
 * <p>Velocity でサーバーを分割すると、SQLite のままではサーバーごとに国のデータが
 * 分裂する。3台で共有したい場合だけ mysql を選ぶ。MySQL が用意できない環境では
 * sqlite のままで従来どおり動く。</p>
 *
 * <h2>SQL は SQLite の書き方で書き、{@link #sql(String)} を通す</h2>
 * <p>各 Manager の SQL 文はテーブル名を <code>{nations}</code> のように波括弧で書く。
 * {@link #sql(String)} が
 * <ul>
 *   <li>波括弧を実テーブル名（MySQL では接頭辞つき）へ置き換え</li>
 *   <li>MySQL のときだけ {@code INSERT OR REPLACE INTO} → {@code REPLACE INTO}、
 *       {@code ON CONFLICT(...) DO UPDATE SET} → {@code ON DUPLICATE KEY UPDATE} へ書き換え</li>
 * </ul>
 * を行う。<b>プレースホルダ {@code ?} の数と順序はどちらの方言でも変わらない</b>ので、
 * 呼び出し側の {@code setXxx} はそのままでよい。
 *
 * <h2>SQLite のときの同時書き込み</h2>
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
   /** ロック待ちの上限。これを超えたら SQLITE_BUSY を返す。SQLite のときだけ使う。 */
   private static final int BUSY_TIMEOUT_MILLIS = 5000;

   private HikariDataSource dataSource;
   private Logger logger;
   private boolean mysql;
   /** MySQL のときだけ付くテーブル名の接頭辞。SQLite では常に空（既存 database.db と互換）。 */
   private String tablePrefix = "";

   /** {@link #sql(String)} の変換結果。文はどれも定数なので、使い回せば毎回書き換えずに済む。 */
   private final Map<String, String> sqlCache = new ConcurrentHashMap<>();

   /**
    * 接続を用意してテーブルを作る。
    *
    * @param path   プラグインのデータフォルダ（SQLite のときのファイル置き場）
    * @param logger ログ出力先
    * @param config plugin の config.yml
    * @return 使える状態になったら true。false のときは呼び出し側がプラグインを止めること
    */
   public boolean setup(String path, Logger logger, FileConfiguration config) {
      this.logger = logger;

      String type = config == null ? "sqlite" : config.getString("database.type", "sqlite");
      type = type == null ? "sqlite" : type.trim().toLowerCase(Locale.ROOT);

      if ("mysql".equals(type)) {
         if (!this.setupMysql(config)) {
            return false;
         }
      } else {
         if (!"sqlite".equals(type)) {
            this.warn("database.type の値 '" + type + "' は不明です。sqlite として起動します。", null);
         }

         if (!this.setupSqlite(path)) {
            return false;
         }
      }

      this.createTables();
      this.updateDatabaseSchema();

      if (this.mysql) {
         new SqliteMigration(this, this.logger).runIfNeeded(path, config);
      }

      return true;
   }

   private boolean setupSqlite(String path) {
      try {
         HikariConfig config = new HikariConfig();
         config.setJdbcUrl("jdbc:sqlite:" + path + "/database.db");
         config.setDriverClassName("org.sqlite.JDBC");
         config.setPoolName("NationSystemPool");
         config.setMaximumPoolSize(10);
         // プールが新しい接続を作るたびに実行される。busy_timeout は接続ごとの設定なので毎回要る。
         config.setConnectionInitSql("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MILLIS);

         this.mysql = false;
         this.tablePrefix = "";
         this.dataSource = new HikariDataSource(config);
      } catch (RuntimeException e) {
         this.warn("SQLite への接続に失敗しました", e);
         return false;
      }

      this.enableWriteAheadLog();
      return true;
   }

   private boolean setupMysql(FileConfiguration config) {
      ConfigurationSection section = config.getConfigurationSection("database.mysql");
      if (section == null) {
         this.warn("database.type が mysql ですが、database.mysql の設定がありません。", null);
         return false;
      }

      String host = section.getString("host", "");
      int port = section.getInt("port", 3306);
      String database = section.getString("database", "");
      String username = section.getString("username", "");
      String password = section.getString("password", "");
      String prefix = section.getString("table-prefix", "nation_");

      if (host == null || host.isBlank() || database == null || database.isBlank()) {
         // 接続情報が空のまま起動されると、SQLite へ書いているつもりで何も保存されない状態になる。
         // どこにも書けないまま遊ばれるより、起動を止めて気づかせる。
         this.warn("database.mysql の host / database が設定されていません。", null);
         return false;
      }

      try {
         HikariConfig hikari = new HikariConfig();
         hikari.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database
            + "?useSSL=false&characterEncoding=utf8&allowPublicKeyRetrieval=true");
         hikari.setUsername(username == null ? "" : username);
         hikari.setPassword(password == null ? "" : password);
         hikari.setPoolName("NationSystemPool");
         hikari.setMaximumPoolSize(10);
         hikari.setMinimumIdle(2);
         hikari.setConnectionTimeout(5000L);
         hikari.setIdleTimeout(600000L);
         hikari.setMaxLifetime(1800000L);

         this.mysql = true;
         this.tablePrefix = prefix == null ? "" : prefix.trim();
         this.dataSource = new HikariDataSource(hikari);

         // プール生成は遅延するので、ここで1本取って本当に繋がるか確かめる。
         try (Connection conn = this.dataSource.getConnection()) {
            this.info("MySQL に接続しました（" + host + ":" + port + "/" + database
               + " / テーブル接頭辞 '" + this.tablePrefix + "'）。");
         }

         return true;
      } catch (SQLException | RuntimeException e) {
         this.warn("MySQL への接続に失敗しました（host=" + host + " port=" + port + " database=" + database + "）", e);
         this.close();
         return false;
      }
   }

   /**
    * WAL を有効にする。SQLite のときだけ意味がある。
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
         for (String ddl : this.mysql ? mysqlSchema() : sqliteSchema()) {
            stmt.execute(this.sql(ddl));
         }
      } catch (SQLException e) {
         this.warn("テーブルの作成に失敗しました", e);
      }
   }

   private static String[] sqliteSchema() {
      return new String[]{
         "CREATE TABLE IF NOT EXISTS {nations} (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, leader_uuid TEXT, created_at TEXT, level INTEGER DEFAULT 1, core_world TEXT, core_x INTEGER, core_y INTEGER, core_z INTEGER, treasury_type TEXT DEFAULT 'LEADER', parent_nation_id INTEGER DEFAULT -1, balance REAL DEFAULT 0, debt REAL DEFAULT 0, war_wins INTEGER DEFAULT 0, colonized_at TEXT, immune_until TEXT, cap_warn_since TEXT)",
         "CREATE TABLE IF NOT EXISTS {territory} (world TEXT, chunk_x INTEGER, chunk_z INTEGER, nation_id INTEGER, PRIMARY KEY(world, chunk_x, chunk_z))",
         "CREATE TABLE IF NOT EXISTS {player_stats} (uuid TEXT PRIMARY KEY, escape_count INTEGER DEFAULT 0, extra_bounty REAL DEFAULT 0, nation_id INTEGER DEFAULT -1, contribution REAL DEFAULT 0, role_id INTEGER DEFAULT -1)",
         "CREATE TABLE IF NOT EXISTS {alliances} (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE, leader_nation_id INTEGER, created_at TEXT)",
         "CREATE TABLE IF NOT EXISTS {alliance_members} (nation_id INTEGER PRIMARY KEY, alliance_id INTEGER)",
         "CREATE TABLE IF NOT EXISTS {pending_treaties} (winner_id INTEGER PRIMARY KEY, loser_id INTEGER)",
         "CREATE TABLE IF NOT EXISTS {nation_logs} (id INTEGER PRIMARY KEY AUTOINCREMENT, nation_id INTEGER, log_type TEXT, content TEXT, timestamp TEXT)",
         "CREATE TABLE IF NOT EXISTS {migration_state} (migration_key TEXT PRIMARY KEY, done INTEGER DEFAULT 0, note TEXT)",
         "CREATE TABLE IF NOT EXISTS {nation_roles} (id INTEGER PRIMARY KEY AUTOINCREMENT, nation_id INTEGER, name TEXT, priority INTEGER DEFAULT 0, perms INTEGER DEFAULT 0, created_at TEXT)",
      };
   }

   /**
    * MySQL 用のスキーマ。
    *
    * <p>SQLite 版とは次の点が違う。移行後も同じ SQL で読み書きできるように、列名と意味は揃えてある。
    * <ul>
    *   <li>{@code TEXT} のうち、主キー・一意キー・検索キーになるものは {@code VARCHAR}。
    *       MySQL は長さの無い TEXT にそのままインデックスを張れない</li>
    *   <li>{@code INTEGER PRIMARY KEY AUTOINCREMENT} → {@code INT AUTO_INCREMENT PRIMARY KEY}</li>
    *   <li>国名やログ本文に日本語が入るので {@code utf8mb4}</li>
    * </ul>
    */
   private static String[] mysqlSchema() {
      return new String[]{
         "CREATE TABLE IF NOT EXISTS {nations} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            // 国名の長さはコマンド側で制限していない。SQLite の TEXT は無制限なので、
            // 一意キーに使える範囲でできるだけ長くしておく（utf8mb4 で 191 文字 = 764 バイト）。
            + "name VARCHAR(191),"
            + "leader_uuid VARCHAR(36),"
            + "created_at VARCHAR(32),"
            + "level INT DEFAULT 1,"
            + "core_world VARCHAR(64), core_x INT, core_y INT, core_z INT,"
            + "treasury_type VARCHAR(16) DEFAULT 'LEADER',"
            + "parent_nation_id INT DEFAULT -1,"
            + "balance DOUBLE DEFAULT 0, debt DOUBLE DEFAULT 0,"
            + "war_wins INT DEFAULT 0,"
            + "colonized_at VARCHAR(32), immune_until VARCHAR(32), cap_warn_since VARCHAR(32),"
            + "PRIMARY KEY (id), UNIQUE KEY uk_nations_name (name)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {territory} ("
            + "world VARCHAR(64) NOT NULL, chunk_x INT NOT NULL, chunk_z INT NOT NULL, nation_id INT,"
            + "PRIMARY KEY (world, chunk_x, chunk_z), KEY idx_territory_nation (nation_id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {player_stats} ("
            + "uuid VARCHAR(36) NOT NULL,"
            + "escape_count INT DEFAULT 0, extra_bounty DOUBLE DEFAULT 0,"
            + "nation_id INT DEFAULT -1, contribution DOUBLE DEFAULT 0,"
            + "role_id INT DEFAULT -1,"
            + "PRIMARY KEY (uuid), KEY idx_player_stats_nation (nation_id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {alliances} ("
            + "id INT NOT NULL AUTO_INCREMENT, name VARCHAR(191), leader_nation_id INT, created_at VARCHAR(32),"
            + "PRIMARY KEY (id), UNIQUE KEY uk_alliances_name (name)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {alliance_members} ("
            + "nation_id INT NOT NULL, alliance_id INT, PRIMARY KEY (nation_id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {pending_treaties} ("
            + "winner_id INT NOT NULL, loser_id INT, PRIMARY KEY (winner_id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {nation_logs} ("
            // timestamp は MySQL の型名と同じ綴り。列名として使えるが、混乱を避けて引用しておく。
            + "id BIGINT NOT NULL AUTO_INCREMENT, nation_id INT, log_type VARCHAR(32), content TEXT, `timestamp` VARCHAR(32),"
            + "PRIMARY KEY (id), KEY idx_nation_logs_nation (nation_id, id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {migration_state} ("
            + "migration_key VARCHAR(64) NOT NULL, done TINYINT DEFAULT 0, note VARCHAR(255),"
            + "PRIMARY KEY (migration_key)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {nation_roles} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "nation_id INT, name VARCHAR(48), priority INT DEFAULT 0,"
            + "perms BIGINT DEFAULT 0, created_at VARCHAR(32),"
            + "PRIMARY KEY (id), KEY idx_nation_roles_nation (nation_id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
      };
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
         // 国家ロール（1.3）。3台が同時に起動しても、遅れた側は duplicate column で握り潰されるだけなので安全。
         this.addColumnIfMissing(stmt, "player_stats", "role_id INTEGER DEFAULT -1");
      } catch (SQLException e) {
         this.warn("スキーマの更新に失敗しました", e);
      }
   }

   private void addColumnIfMissing(Statement stmt, String table, String columnDdl) {
      try {
         stmt.execute("ALTER TABLE " + this.table(table) + " ADD COLUMN " + columnDdl);
      } catch (SQLException ignored) {
         // 既に列がある場合。想定内なので何もしない。
      }
   }

   public Connection getConnection() throws SQLException {
      if (this.dataSource == null) {
         throw new SQLException("データベースに接続していません。");
      }

      return this.dataSource.getConnection();
   }

   /** MySQL に繋いでいるか。 */
   public boolean isMysql() {
      return this.mysql;
   }

   /** 論理テーブル名 → 実テーブル名。MySQL のときだけ接頭辞が付く。 */
   public String table(String logicalName) {
      return this.tablePrefix + logicalName;
   }

   /**
    * SQLite の書き方で書いた SQL を、いま繋いでいる方言へ直す。
    *
    * <p>置き換えるのは次の3つだけ。<b>プレースホルダの数と順序は変えない。</b>
    * <ul>
    *   <li><code>{テーブル名}</code> → 接頭辞つきの実テーブル名</li>
    *   <li>{@code INSERT OR REPLACE INTO} → MySQL では {@code REPLACE INTO}</li>
    *   <li>{@code ON CONFLICT(...) DO UPDATE SET} → MySQL では {@code ON DUPLICATE KEY UPDATE}</li>
    * </ul>
    *
    * <p>MySQL の {@code ON DUPLICATE KEY UPDATE} は「どれかの一意キーが衝突したら」で、
    * SQLite の {@code ON CONFLICT(列)} のように衝突対象の列を指定できない。
    * この差が問題になるのは1つの表に複数の一意キーがある場合だが、
    * ここで使っている表はどれも主キーしか一意キーを持たないので同じ意味になる。
    */
   public String sql(String template) {
      String cached = this.sqlCache.get(template);
      if (cached != null) {
         return cached;
      }

      String result = template;
      if (this.mysql) {
         result = result.replaceAll("(?i)\\bINSERT\\s+OR\\s+REPLACE\\s+INTO\\b", "REPLACE INTO");
         result = result.replaceAll("(?i)\\bON\\s+CONFLICT\\s*\\([^)]*\\)\\s*DO\\s+UPDATE\\s+SET\\b", "ON DUPLICATE KEY UPDATE");
      }

      result = expandTables(result, this.tablePrefix);

      this.sqlCache.put(template, result);
      return result;
   }

   /** <code>{名前}</code> を <code>接頭辞名</code> に置き換える。 */
   private static String expandTables(String template, String prefix) {
      StringBuilder out = new StringBuilder(template.length() + 32);
      int at = 0;

      while (at < template.length()) {
         int open = template.indexOf('{', at);
         if (open < 0) {
            out.append(template, at, template.length());
            break;
         }

         int close = template.indexOf('}', open);
         if (close < 0) {
            out.append(template, at, template.length());
            break;
         }

         out.append(template, at, open).append(prefix).append(template, open + 1, close);
         at = close + 1;
      }

      return out.toString();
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
         conn = this.getConnection();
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
         this.dataSource = null;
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

   private void info(String message) {
      if (this.logger != null) {
         this.logger.info(message);
      } else {
         System.out.println("[NationSystem] " + message);
      }
   }

   /** {@link #inTransaction} に渡す処理。 */
   @FunctionalInterface
   public interface TransactionBody {
      void run(Connection conn) throws SQLException;
   }
}
