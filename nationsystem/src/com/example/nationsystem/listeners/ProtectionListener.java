package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import java.util.Iterator;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.inventory.ItemStack;

public class ProtectionListener implements Listener {
   private final NationPlugin plugin;

   public ProtectionListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void onBeaconPlace(BlockPlaceEvent event) {
      Player player = event.getPlayer();
      ItemStack item = event.getItemInHand();
      if (item.getType() == Material.BEACON && item.hasItemMeta() && item.getItemMeta().hasCustomModelData() && item.getItemMeta().getCustomModelData() == 1001
         )
       {
         event.setCancelled(true);
         if (this.plugin.getNationManager().getPlayerNationId(player.getUniqueId()) != -1) {
            player.sendMessage(Component.text("あなたはすでに国家に所属しています。", NamedTextColor.RED));
            return;
         }

         this.plugin.getNationManager().pendingFoundingLocations.put(player.getUniqueId(), event.getBlock().getLocation());
         this.plugin.getGuiManager().openCreationConfirmGUI(player);
      }
   }

   @EventHandler
   public void onBlockBreak(BlockBreakEvent event) {
      Block b = event.getBlock();
      Integer nid = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
      if (nid != null && !this.plugin.getNationManager().isPlayerInNation(event.getPlayer(), nid)) {
         event.setCancelled(true);
         event.getPlayer().sendMessage(Component.text("他国の領土です。", NamedTextColor.RED));
      }
   }

   @EventHandler
   public void onBlockPlace(BlockPlaceEvent event) {
      Block b = event.getBlock();
      Integer nid = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
      if (nid != null && !this.plugin.getNationManager().isPlayerInNation(event.getPlayer(), nid)) {
         event.setCancelled(true);
         event.getPlayer().sendMessage(Component.text("他国の領土です。", NamedTextColor.RED));
      }
   }

   @EventHandler
   public void onLiquidFlow(BlockFromToEvent event) {
      Block from = event.getBlock();
      Block to = event.getToBlock();
      if (from.getType() == Material.LAVA || from.getType() == Material.WATER) {
         Integer nationTo = this.plugin.getTerritoryManager().getNationAt(to.getChunk());
         Integer nationFrom = this.plugin.getTerritoryManager().getNationAt(from.getChunk());
         if (nationTo != null && !Objects.equals(nationFrom, nationTo)) {
            event.setCancelled(true);
         }
      }
   }

   @EventHandler
   public void onBlockExplode(BlockExplodeEvent event) {
      Iterator<Block> iterator = event.blockList().iterator();

      while (iterator.hasNext()) {
         Block b = iterator.next();
         Integer blockNationId = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
         if (blockNationId != null) {
            iterator.remove();
         }
      }
   }

   @EventHandler
   public void onEntityExplode(EntityExplodeEvent event) {
      Iterator<Block> iterator = event.blockList().iterator();

      while (iterator.hasNext()) {
         Block b = iterator.next();
         Integer blockNationId = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
         if (blockNationId != null) {
            boolean allowed = false;
            if (event.getEntity() instanceof TNTPrimed tnt
               && tnt.getSource() instanceof Player igniter
               && this.plugin.getNationManager().isPlayerInNation(igniter, blockNationId)) {
               allowed = true;
            }

            if (!allowed) {
               iterator.remove();
            }
         }
      }
   }

   @EventHandler
   public void onExplosionDamage(EntityDamageByEntityEvent event) {
      if (event.getCause() == DamageCause.BLOCK_EXPLOSION || event.getCause() == DamageCause.ENTITY_EXPLOSION) {
         Entity victim = event.getEntity();
         Integer victimNationId = this.plugin.getTerritoryManager().getNationAt(victim.getLocation().getChunk());
         if (victimNationId != null) {
            boolean allowed = false;
            if (event.getDamager() instanceof TNTPrimed tnt
               && tnt.getSource() instanceof Player igniter
               && this.plugin.getNationManager().isPlayerInNation(igniter, victimNationId)) {
               allowed = true;
            }

            if (!allowed) {
               event.setCancelled(true);
            }
         }
      }
   }
}
