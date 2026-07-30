package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Chunk;

public class TerritoryManager {
   private final NationPlugin plugin;
   private final Map<String, Integer> cache = new HashMap<>();

   public TerritoryManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   private void load() {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         Statement stmt = conn.createStatement();
      ) {
         ResultSet rs = stmt.executeQuery("SELECT * FROM territory");

         while (rs.next()) {
            this.cache.put(rs.getString("world") + "," + rs.getInt("chunk_x") + "," + rs.getInt("chunk_z"), rs.getInt("nation_id"));
         }
      } catch (SQLException var9) {
         var9.printStackTrace();
      }
   }

   public void claimChunk(int id, Chunk c) {
      this.cache.put(c.getWorld().getName() + "," + c.getX() + "," + c.getZ(), id);

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO territory (world, chunk_x, chunk_z, nation_id) VALUES (?,?,?,?)");
      ) {
         ps.setString(1, c.getWorld().getName());
         ps.setInt(2, c.getX());
         ps.setInt(3, c.getZ());
         ps.setInt(4, id);
         ps.executeUpdate();
      } catch (SQLException var11) {
         var11.printStackTrace();
      }
   }

   public void removeTerritory(int nationId) {
      this.cache.values().removeIf(value -> value == nationId);

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement("DELETE FROM territory WHERE nation_id = ?");
      ) {
         ps.setInt(1, nationId);
         ps.executeUpdate();
      } catch (SQLException var10) {
         var10.printStackTrace();
      }
   }

   public Integer getNationAt(Chunk c) {
      return this.getNationAt(c.getWorld().getName(), c.getX(), c.getZ());
   }

   public Integer getNationAt(String world, int cx, int cz) {
      return this.cache.get(world + "," + cx + "," + cz);
   }
}
