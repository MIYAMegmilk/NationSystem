package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;

public class TerritoryListener implements Listener {
   private final NationPlugin plugin;

   public TerritoryListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @EventHandler
   public void onMove(PlayerMoveEvent event) {
      if (event.getFrom().getBlockX() != event.getTo().getBlockX()
         || event.getFrom().getBlockY() != event.getTo().getBlockY()
         || event.getFrom().getBlockZ() != event.getTo().getBlockZ()) {
         Player p = event.getPlayer();
         Location to = event.getTo();
         Location from = event.getFrom();
         String world = to.getWorld().getName();
         Integer toId = this.plugin.getTerritoryManager().getNationAt(to.getChunk());
         Integer fromId = this.plugin.getTerritoryManager().getNationAt(from.getChunk());
         // Integer 同士を != で比べると参照比較になる。Integer のキャッシュは -128〜127 なので、
         // 国が128個を超えた時点で「同じ国の中を歩いても毎回入国判定」になっていた。
         if (!java.util.Objects.equals(toId, fromId)) {
            if (toId != null) {
               Nation n = this.plugin.getNationManager().getNation(toId);
               p.sendActionBar(Component.text("入国: " + (n != null ? n.getName() : "不明"), NamedTextColor.GREEN));
               p.playSound(to, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8F, 1.0F);
            } else {
               p.sendActionBar(Component.text("出国: 荒野", NamedTextColor.GRAY));
            }
         } else if (toId == null) {
            int pcx = to.getBlockX() >> 4;
            int pcz = to.getBlockZ() >> 4;
            double px = to.getX();
            double pz = to.getZ();
            double minDistance = Double.MAX_VALUE;
            int nearestNationId = -1;

            for (int dx = -2; dx <= 2; dx++) {
               for (int dz = -2; dz <= 2; dz++) {
                  Integer nId = this.plugin.getTerritoryManager().getNationAt(world, pcx + dx, pcz + dz);
                  if (nId != null) {
                     double dist = this.getDistanceToChunk(px, pz, pcx + dx, pcz + dz);
                     if (dist < minDistance) {
                        minDistance = dist;
                        nearestNationId = nId;
                     }
                  }
               }
            }

            if (nearestNationId != -1) {
               Nation nearestNation = this.plugin.getNationManager().getNation(nearestNationId);
               String nationName = nearestNation != null ? nearestNation.getName() : "不明";
               if (minDistance <= 5.0) {
                  p.sendActionBar(
                     Component.text("⚠ 国境まで：" + String.format("%.1f", minDistance) + "m (" + nationName + ")", NamedTextColor.RED, TextDecoration.BOLD)
                  );
               } else if (minDistance <= 20.0) {
                  p.sendActionBar(Component.text("国境まで：" + String.format("%.1f", minDistance) + "m (" + nationName + ")", NamedTextColor.YELLOW));
               }
            }
         }
      }
   }

   private double getDistanceToChunk(double px, double pz, int chunkX, int chunkZ) {
      double minX = chunkX * 16.0;
      double maxX = minX + 16.0;
      double minZ = chunkZ * 16.0;
      double maxZ = minZ + 16.0;
      double closestX = Math.max(minX, Math.min(px, maxX));
      double closestZ = Math.max(minZ, Math.min(pz, maxZ));
      double dx = px - closestX;
      double dz = pz - closestZ;
      return Math.sqrt(dx * dx + dz * dz);
   }
}
