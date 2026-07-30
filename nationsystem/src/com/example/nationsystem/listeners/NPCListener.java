package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;

public class NPCListener implements Listener {
   private final NationPlugin plugin;

   public NPCListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @EventHandler
   public void onVillagerClick(PlayerInteractEntityEvent event) {
      if (event.getRightClicked().getType() == EntityType.VILLAGER) {
         Villager villager = (Villager)event.getRightClicked();
         if (villager.customName() != null) {
            String name = PlainTextComponentSerializer.plainText().serialize(villager.customName());
            if (name.contains("国家役人")) {
               event.setCancelled(true);
               this.plugin.getGuiManager().openOfficeMenu(event.getPlayer());
            }
         }
      }
   }

   @EventHandler
   public void onNPCDamage(EntityDamageEvent event) {
      if (event.getEntity() instanceof Villager villager) {
         if (villager.customName() != null) {
            String name = PlainTextComponentSerializer.plainText().serialize(villager.customName());
            if (name.contains("国家役人")) {
               event.setCancelled(true);
            }
         }
      }
   }
}
