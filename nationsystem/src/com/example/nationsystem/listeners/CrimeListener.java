package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import java.util.Set;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;

public class CrimeListener implements Listener {
   private final NationPlugin plugin;
   private final Set<InventoryType> storableTypes = Set.of(
      InventoryType.CHEST, InventoryType.BARREL, InventoryType.SHULKER_BOX, InventoryType.HOPPER, InventoryType.DISPENSER, InventoryType.DROPPER
   );

   public CrimeListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onSteal(InventoryClickEvent event) {
      if (event.getWhoClicked() instanceof Player player) {
         Inventory inv = event.getInventory();
         if (inv.getType() != InventoryType.CRAFTING && inv.getType() != InventoryType.PLAYER) {
            if (this.storableTypes.contains(inv.getType())) {
               if (inv.getLocation() != null) {
                  Block block = inv.getLocation().getBlock();
                  Integer nationId = this.plugin.getTerritoryManager().getNationAt(block.getChunk());
                  if (nationId != null) {
                     // 以前はリーダーしか除外しておらず、一般国民が自国の収納を触るだけで盗賊になっていた
                     if (!this.plugin.getNationManager().isPlayerInNation(player, nationId)) {
                        if (event.getRawSlot() < inv.getSize()) {
                           this.plugin.getCrimeManager().setCriminal(player, nationId);
                        }
                     }
                  }
               }
            }
         }
      }
   }
}
