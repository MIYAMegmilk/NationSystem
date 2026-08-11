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
         // ---- 戦争システム再設計（1.5）。状態の正は DB に置き、3台は version 列のポーリングで追従する ----
         // 状態機械の正。ルールは宣戦時のスナップショットで、途中の config 変更に影響されない
         "CREATE TABLE IF NOT EXISTS {wars} (id INTEGER PRIMARY KEY AUTOINCREMENT, attacker_id INTEGER NOT NULL, defender_id INTEGER NOT NULL, status TEXT, victory TEXT, protection_off INTEGER DEFAULT 0, looting_allowed INTEGER DEFAULT 0, max_combatants INTEGER DEFAULT 0, scheduled_start TEXT, reparation_cap INTEGER DEFAULT 0, practice_mode INTEGER DEFAULT 0, attacker_core_hits INTEGER DEFAULT 0, defender_core_hits INTEGER DEFAULT 0, core_max_hits INTEGER DEFAULT 0, attacker_core_uuid TEXT, defender_core_uuid TEXT, noshow_count INTEGER DEFAULT 0, winner_id INTEGER, declared_at TEXT, started_at TEXT, ended_at TEXT, version INTEGER DEFAULT 0)",
         // active_lock は参戦中だけ nation_id が入り、終戦で NULL に戻す。
         // UNIQUE は NULL の重複を許すので、「1国が同時に参加できる戦争は1つ」を DB が保証する
         "CREATE TABLE IF NOT EXISTS {war_participants} (id INTEGER PRIMARY KEY AUTOINCREMENT, war_id INTEGER NOT NULL, nation_id INTEGER NOT NULL, side TEXT, is_helper INTEGER DEFAULT 0, active_lock INTEGER, UNIQUE(war_id, nation_id), UNIQUE(active_lock))",
         // 承諾待ちの宣戦（ルール込み）。casus_belli_id が入っていれば事由による一方的宣戦
         "CREATE TABLE IF NOT EXISTS {war_proposals} (id INTEGER PRIMARY KEY AUTOINCREMENT, attacker_id INTEGER NOT NULL, defender_id INTEGER NOT NULL, victory TEXT, protection_off INTEGER DEFAULT 0, looting_allowed INTEGER DEFAULT 0, max_combatants INTEGER DEFAULT 0, scheduled_start TEXT, reparation_cap INTEGER DEFAULT 0, practice_mode INTEGER DEFAULT 0, casus_belli_id INTEGER, status TEXT DEFAULT 'PENDING', created_at TEXT, expires_at TEXT)",
         // 開戦事由。PK 1件 = 1事由、使ったら consumed_war_id が入る
         "CREATE TABLE IF NOT EXISTS {casus_belli} (id INTEGER PRIMARY KEY AUTOINCREMENT, holder_nation_id INTEGER NOT NULL, target_nation_id INTEGER NOT NULL, type TEXT, killer_uuid TEXT, victim_uuid TEXT, created_at TEXT, expires_at TEXT, consumed_war_id INTEGER)",
         // 占領の旗。raising_lock は進行中だけ 1、撤去・完了で NULL。
         // UNIQUE に raising_lock を含めることで「同じチャンクに進行中の旗は1本」を DB が保証する
         "CREATE TABLE IF NOT EXISTS {war_flags} (id INTEGER PRIMARY KEY AUTOINCREMENT, war_id INTEGER NOT NULL, world TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL, placed_by TEXT, hits INTEGER DEFAULT 0, progress_seconds INTEGER DEFAULT 0, status TEXT DEFAULT 'RAISING', raising_lock INTEGER, placed_at TEXT, ended_at TEXT, UNIQUE(war_id, world, chunk_x, chunk_z, raising_lock))",
         // 全遷移の監査・巻き戻し用。server はどの台（main / sigen / hub）で起きたか
         "CREATE TABLE IF NOT EXISTS {war_events} (id INTEGER PRIMARY KEY AUTOINCREMENT, war_id INTEGER, server TEXT, event_type TEXT, actor_uuid TEXT, detail TEXT, created_at TEXT)",
         // 終戦後の CoreProtect 復元の予約。開戦（ACTIVE 遷移）時に当事国の領土範囲（外接矩形）と
         // 巻き戻し対象プレイヤー名を書き、終戦フックでワールドを持つサーバーが実行して DONE にする。
         // enemy_names はプレイヤー名のカンマ区切り（CoreProtect の restrictUsers は名前指定。改名で切れるのは既知の制限）。
         // UNIQUE(war_id, nation_id, world) で、3台が同時に予約しても1行しか入らない
         "CREATE TABLE IF NOT EXISTS {war_rollback_queue} (id INTEGER PRIMARY KEY AUTOINCREMENT, war_id INTEGER NOT NULL, nation_id INTEGER NOT NULL, world TEXT NOT NULL, min_chunk_x INTEGER, min_chunk_z INTEGER, max_chunk_x INTEGER, max_chunk_z INTEGER, chunk_count INTEGER DEFAULT 0, enemy_names TEXT, actor_nations TEXT, started_at TEXT, state TEXT DEFAULT 'PENDING', created_at TEXT, UNIQUE(war_id, nation_id, world))",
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
         // ---- 戦争システム再設計（1.5）。列の意味は SQLite 版のコメントを参照 ----
         "CREATE TABLE IF NOT EXISTS {wars} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "attacker_id INT NOT NULL, defender_id INT NOT NULL,"
            + "status VARCHAR(16), victory VARCHAR(16),"
            + "protection_off TINYINT DEFAULT 0, looting_allowed TINYINT DEFAULT 0,"
            + "max_combatants INT DEFAULT 0, scheduled_start VARCHAR(32),"
            + "reparation_cap BIGINT DEFAULT 0, practice_mode TINYINT DEFAULT 0,"
            + "attacker_core_hits INT DEFAULT 0, defender_core_hits INT DEFAULT 0, core_max_hits INT DEFAULT 0,"
            + "attacker_core_uuid VARCHAR(36), defender_core_uuid VARCHAR(36),"
            + "noshow_count INT DEFAULT 0, winner_id INT,"
            + "declared_at VARCHAR(32), started_at VARCHAR(32), ended_at VARCHAR(32),"
            + "version INT DEFAULT 0,"
            + "PRIMARY KEY (id), KEY idx_wars_status (status)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         // MySQL でも UNIQUE 索引は NULL の重複を許す（2026-08-08 に開発機 MariaDB 11.8 で実測。
         // 本番 MySQL 8.4 も同仕様）。active_lock が NULL の行（終戦済み）は何行あってもよい
         "CREATE TABLE IF NOT EXISTS {war_participants} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "war_id INT NOT NULL, nation_id INT NOT NULL,"
            + "side VARCHAR(16), is_helper TINYINT DEFAULT 0, active_lock INT,"
            + "PRIMARY KEY (id),"
            + "UNIQUE KEY uk_wp_war_nation (war_id, nation_id),"
            + "UNIQUE KEY uk_wp_active (active_lock)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {war_proposals} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "attacker_id INT NOT NULL, defender_id INT NOT NULL,"
            + "victory VARCHAR(16),"
            + "protection_off TINYINT DEFAULT 0, looting_allowed TINYINT DEFAULT 0,"
            + "max_combatants INT DEFAULT 0, scheduled_start VARCHAR(32),"
            + "reparation_cap BIGINT DEFAULT 0, practice_mode TINYINT DEFAULT 0,"
            + "casus_belli_id INT, status VARCHAR(16) DEFAULT 'PENDING',"
            + "created_at VARCHAR(32), expires_at VARCHAR(32),"
            + "PRIMARY KEY (id), KEY idx_wprop_defender (defender_id, status)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {casus_belli} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "holder_nation_id INT NOT NULL, target_nation_id INT NOT NULL,"
            + "type VARCHAR(8), killer_uuid VARCHAR(36), victim_uuid VARCHAR(36),"
            + "created_at VARCHAR(32), expires_at VARCHAR(32), consumed_war_id INT,"
            + "PRIMARY KEY (id), KEY idx_cb_pair (holder_nation_id, target_nation_id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {war_flags} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "war_id INT NOT NULL, world VARCHAR(64) NOT NULL, chunk_x INT NOT NULL, chunk_z INT NOT NULL,"
            + "placed_by VARCHAR(36), hits INT DEFAULT 0, progress_seconds INT DEFAULT 0,"
            + "status VARCHAR(16) DEFAULT 'RAISING', raising_lock TINYINT,"
            + "placed_at VARCHAR(32), ended_at VARCHAR(32),"
            + "PRIMARY KEY (id),"
            + "UNIQUE KEY uk_wf_raising (war_id, world, chunk_x, chunk_z, raising_lock)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {war_events} ("
            + "id BIGINT NOT NULL AUTO_INCREMENT,"
            + "war_id INT, server VARCHAR(16), event_type VARCHAR(32),"
            + "actor_uuid VARCHAR(36), detail TEXT, created_at VARCHAR(32),"
            + "PRIMARY KEY (id), KEY idx_war_events_war (war_id, id)"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4",
         "CREATE TABLE IF NOT EXISTS {war_rollback_queue} ("
            + "id INT NOT NULL AUTO_INCREMENT,"
            + "war_id INT NOT NULL, nation_id INT NOT NULL, world VARCHAR(64) NOT NULL,"
            + "min_chunk_x INT, min_chunk_z INT, max_chunk_x INT, max_chunk_z INT, chunk_count INT DEFAULT 0,"
            + "enemy_names TEXT, actor_nations TEXT, started_at VARCHAR(32),"
            + "state VARCHAR(16) DEFAULT 'PENDING', created_at VARCHAR(32),"
            + "PRIMARY KEY (id),"
            + "UNIQUE KEY uk_wrq_war_nation_world (war_id, nation_id, world),"
            + "KEY idx_wrq_state (state)"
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
         // 国名の変更（1.6.4）。最後に改名した日時を持ち、/nation name のクールタイム判定に使う。
         // 既存行は NULL のまま＝一度も改名していない扱いになり、初回は待たずに改名できる。
         this.addColumnIfMissing(stmt, "nations", "renamed_at VARCHAR(32)");
         // 国家ロール（1.3）。3台が同時に起動しても、遅れた側は duplicate column で握り潰されるだけなので安全。
         this.addColumnIfMissing(stmt, "player_stats", "role_id INTEGER DEFAULT -1");
         // 戦争システム再設計（1.5 phase 0）。占領で得た土地（SPOILS）を通常の領有（CLAIM）と
         // 区別する。SPOILS は領土上限の別枠で数え、unclaim すると権利ごと消える。
         this.addColumnIfMissing(stmt, "territory", "source VARCHAR(16) DEFAULT 'CLAIM'");
         this.addColumnIfMissing(stmt, "territory", "war_id INTEGER");
         // 占領旗の発光マーカー（1.5.1）。旗ブロック位置に出す BlockDisplay の UUID。
         // ワールドを持つサーバーだけが書き、再起動リカバリで古い個体の削除に使う。
         this.addColumnIfMissing(stmt, "war_flags", "marker_uuid VARCHAR(36)");
         // 戦争ごとの数値ルール（1.6）。宣戦GUIで設定するスナップショット列で、
         // {wars} と {war_proposals} の両方に持つ。既存行は NULL のまま残し、
         // 読み出し側（WarManager.readRules）が war.limits.* の default で補完する。
         // version 列・条件付き UPDATE の排他には一切触れない（列を足すだけ）。
         this.addColumnIfMissing(stmt, "wars", "rule_flag_capture_seconds INT");
         this.addColumnIfMissing(stmt, "wars", "rule_combat_minutes INT");
         this.addColumnIfMissing(stmt, "wars", "rule_flag_max_active INT");
         this.addColumnIfMissing(stmt, "wars", "rule_flag_cooldown_seconds INT");
         this.addColumnIfMissing(stmt, "wars", "rule_occupation_mode VARCHAR(8)");
         this.addColumnIfMissing(stmt, "wars", "rule_occupation_value INT");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_flag_capture_seconds INT");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_combat_minutes INT");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_flag_max_active INT");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_flag_cooldown_seconds INT");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_occupation_mode VARCHAR(8)");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_occupation_value INT");
         // 戦争ごとの KeepInventory（1.6）。ON なら交戦者は戦争中の死亡で持ち物を落とさない。
         // 既存行の NULL は読み出し側（WarManager.readRules）が
         // war.limits.keep-inventory-default で補完する（他の rule_* 列と同じ流儀）
         this.addColumnIfMissing(stmt, "wars", "rule_keep_inventory INTEGER");
         this.addColumnIfMissing(stmt, "war_proposals", "rule_keep_inventory INTEGER");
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
    * <b>nations / alliances は主キーのほかに name の一意キーも持つ</b>ので、
    * これらの表への upsert はこの書き換えに乗せないこと（どちらのキーで衝突したか
    * 区別できず、意図しない行を上書きし得る）。
    *
    * <p>また、SET 句の中身（SQLite の {@code excluded.列} など）は書き換えない。
    * 更新値に「挿入しようとした行の値」を使う upsert は、{@link #isMysql()} で
    * 方言ごとに文を分けること（TerritoryManager.claimChunk が前例）。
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
