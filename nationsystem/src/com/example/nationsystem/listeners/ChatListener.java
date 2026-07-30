package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.NationManager;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

public class ChatListener implements Listener {
   private final NationPlugin plugin;

   public ChatListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onPlayerInput(AsyncChatEvent event) {
      Player player = event.getPlayer();
      String message = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
      Long disbandRequestedAt = this.plugin.getNationManager().pendingDisband.remove(player.getUniqueId());
      if (disbandRequestedAt != null) {
         if (System.currentTimeMillis() - disbandRequestedAt > NationManager.DISBAND_CONFIRM_MILLIS) {
            player.sendMessage(Component.text("解散の確認時間が過ぎたため、取り消しました。", NamedTextColor.GRAY));
         } else if (message.equalsIgnoreCase("confirm")) {
            event.setCancelled(true);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getNationManager().deleteNation(player));
            return;
         } else {
            player.sendMessage(Component.text("国家の解散を取り消しました。", NamedTextColor.GRAY));
         }
      }

      if (this.plugin.getNationManager().hasPendingInvite(player.getUniqueId())) {
         if (message.equals("はい")) {
            event.setCancelled(true);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getNationManager().handleInviteResponse(player, true));
            return;
         }

         if (message.equals("いいえ")) {
            event.setCancelled(true);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getNationManager().handleInviteResponse(player, false));
            return;
         }
      }

      if (this.plugin.getNationManager().awaitingManualLog.containsKey(player.getUniqueId())
         && this.plugin.getNationManager().awaitingManualLog.get(player.getUniqueId()) == -99) {
         event.setCancelled(true);
         this.plugin.getNationManager().awaitingManualLog.remove(player.getUniqueId());
         Location loc = this.plugin.getNationManager().pendingFoundingLocations.remove(player.getUniqueId());
         if (loc != null) {
            Bukkit.getScheduler()
               .runTask(
                  this.plugin,
                  () -> {
                     boolean success = this.plugin.getNationManager().createNation(player, message, loc);
                     if (success) {
                        for (int i = 0; i < player.getInventory().getSize(); i++) {
                           ItemStack item = player.getInventory().getItem(i);
                           if (item != null
                              && item.getType() == Material.BEACON
                              && item.hasItemMeta()
                              && item.getItemMeta().hasCustomModelData()
                              && item.getItemMeta().getCustomModelData() == 1001) {
                              item.setAmount(item.getAmount() - 1);
                              player.getInventory().setItem(i, item);
                              break;
                           }
                        }
                     }
                  }
               );
         }
      } else if (this.plugin.getAllianceManager().getAwaitingAllianceName().containsKey(player.getUniqueId())) {
         event.setCancelled(true);
         this.plugin.getAllianceManager().getAwaitingAllianceName().remove(player.getUniqueId());
         Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getAllianceManager().createAlliance(player, message));
      } else if (this.plugin.getTreatyManager().getAwaitingAmount().containsKey(player.getUniqueId())) {
         event.setCancelled(true);

         try {
            double a = Double.parseDouble(message);
            this.plugin.getTreatyManager().getAwaitingAmount().remove(player.getUniqueId());
            Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getTreatyManager().startNegotiation(player, a, false));
         } catch (Exception var7) {
            this.plugin.getLogger().warning("ChatListener: " + var7.getMessage());
         }
      } else if (this.plugin.getNationManager().awaitingDeposit.containsKey(player.getUniqueId())) {
         event.setCancelled(true);
         int id = this.plugin.getNationManager().awaitingDeposit.remove(player.getUniqueId());

         try {
            double a = Double.parseDouble(message);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getNationManager().depositToTreasury(player, id, a));
         } catch (Exception var8) {
            this.plugin.getLogger().warning("ChatListener: " + var8.getMessage());
         }
      } else if (this.plugin.getNationManager().awaitingWithdraw.containsKey(player.getUniqueId())) {
         event.setCancelled(true);
         int id = this.plugin.getNationManager().awaitingWithdraw.remove(player.getUniqueId());

         try {
            double a = Double.parseDouble(message);
            Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getNationManager().withdrawFromTreasury(player, id, a));
         } catch (Exception var9) {
            this.plugin.getLogger().warning("ChatListener: " + var9.getMessage());
         }
      } else {
         if (this.plugin.getNationManager().awaitingRepayment.containsKey(player.getUniqueId())) {
            event.setCancelled(true);
            int id = this.plugin.getNationManager().awaitingRepayment.remove(player.getUniqueId());

            try {
               double a = Double.parseDouble(message);
               Bukkit.getScheduler().runTask(this.plugin, () -> this.plugin.getNationManager().repayNationDebt(player, id, a));
            } catch (Exception var10) {
               this.plugin.getLogger().warning("ChatListener: " + var10.getMessage());
            }
         }
      }
   }
}
