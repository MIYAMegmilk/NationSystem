package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

public class CombatListener implements Listener {
   private final NationPlugin plugin;
   private final NamespacedKey bountyKey;
   private final NamespacedKey uuidKey;

   public CombatListener(NationPlugin plugin) {
      this.plugin = plugin;
      this.bountyKey = new NamespacedKey(plugin, "bounty_amount");
      this.uuidKey = new NamespacedKey(plugin, "criminal_uuid");
   }

   @EventHandler
   public void onPlayerDeath(PlayerDeathEvent event) {
      Player victim = event.getEntity();
      Player killer = victim.getKiller();
      int escapes = this.plugin.getCrimeManager().getEscapeCount(victim.getUniqueId());
      boolean isCriminalNow = this.plugin.getCrimeManager().isCriminal(victim.getUniqueId());
      if (isCriminalNow || escapes >= 3) {
         double bounty = this.plugin.getCrimeManager().getTotalBounty(victim.getUniqueId());
         if (escapes >= 3 && bounty > 0.0) {
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta)head.getItemMeta();
            if (meta != null) {
               meta.setOwningPlayer(victim);
               meta.displayName(Component.text(victim.getName() + " の首", NamedTextColor.RED));
               List<Component> lore = new ArrayList<>();
               lore.add(MiniMessage.miniMessage().deserialize("<gray>討伐対象: <white>" + victim.getName()));
               lore.add(MiniMessage.miniMessage().deserialize("<gray>賞金額: <gold>" + String.format("%,.0f", bounty) + "円"));
               meta.lore(lore);
               meta.getPersistentDataContainer().set(this.bountyKey, PersistentDataType.DOUBLE, bounty);
               meta.getPersistentDataContainer().set(this.uuidKey, PersistentDataType.STRING, victim.getUniqueId().toString());
               head.setItemMeta(meta);
            }

            event.getDrops().add(head);
            if (killer != null) {
               killer.sendMessage(MiniMessage.miniMessage().deserialize("<gold>[討伐] 指名手配犯 " + victim.getName() + " を倒しました！"));
            }
         }

         this.plugin.getCrimeManager().resetCriminalStatus(victim.getUniqueId());
      }
   }
}
