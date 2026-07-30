package com.example.nationsystem.database;

import com.yourserver.nationsystem.libs.hikari.HikariConfig;
import com.yourserver.nationsystem.libs.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

public class DatabaseManager {
   private HikariDataSource dataSource;

   public void setup(String path) {
      HikariConfig config = new HikariConfig();
      config.setJdbcUrl("jdbc:sqlite:" + path + "/database.db");
      config.setDriverClassName("org.sqlite.JDBC");
      config.setPoolName("NationSystemPool");
      config.setMaximumPoolSize(10);
      this.dataSource = new HikariDataSource(config);
      this.createTables();
      this.updateDatabaseSchema();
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
      } catch (SQLException var9) {
         var9.printStackTrace();
      }
   }

   private void updateDatabaseSchema() {
      try (
         Connection conn = this.dataSource.getConnection();
         Statement stmt = conn.createStatement();
      ) {
         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN parent_nation_id INTEGER DEFAULT -1");
         } catch (SQLException var15) {
         }

         try {
            stmt.execute("ALTER TABLE player_stats ADD COLUMN nation_id INTEGER DEFAULT -1");
         } catch (SQLException var14) {
         }

         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN balance REAL DEFAULT 0");
         } catch (SQLException var13) {
         }

         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN debt REAL DEFAULT 0");
         } catch (SQLException var12) {
         }

         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN war_wins INTEGER DEFAULT 0");
         } catch (SQLException var11) {
         }

         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN colonized_at TEXT");
         } catch (SQLException var10) {
         }

         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN immune_until TEXT");
         } catch (SQLException var9) {
         }

         try {
            stmt.execute("ALTER TABLE player_stats ADD COLUMN contribution REAL DEFAULT 0");
         } catch (SQLException var8) {
         }

         try {
            stmt.execute("ALTER TABLE nations ADD COLUMN cap_warn_since TEXT");
         } catch (SQLException var7) {
         }
      } catch (SQLException var18) {
         var18.printStackTrace();
      }
   }

   public Connection getConnection() throws SQLException {
      return this.dataSource.getConnection();
   }

   public void close() {
      if (this.dataSource != null) {
         this.dataSource.close();
      }
   }
}
