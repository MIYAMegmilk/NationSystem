package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.api.EconomyHook;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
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
      int wantedAt = this.plugin.getConfigManager().crimeWantedEscapeCount;
      int escapes = this.plugin.getCrimeManager().getEscapeCount(victim.getUniqueId());
      boolean isCriminalNow = this.plugin.getCrimeManager().isCriminal(victim.getUniqueId());
      if (isCriminalNow || escapes >= wantedAt) {
         double bounty = this.plugin.getCrimeManager().getTotalBounty(victim.getUniqueId());
         if (escapes >= wantedAt && bounty > 0.0) {
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta)head.getItemMeta();
            if (meta != null) {
               meta.setOwningPlayer(victim);
               meta.displayName(Component.text(victim.getName() + " の首", NamedTextColor.RED));
               List<Component> lore = new ArrayList<>();
               lore.add(MiniMessage.miniMessage().deserialize("<gray>討伐対象: <white>" + victim.getName()));
               lore.add(MiniMessage.miniMessage().deserialize("<gray>賞金額: <gold>" + String.format("%,.0f", bounty) + "円"));
               lore.add(MiniMessage.miniMessage().deserialize("<yellow>手に持って右クリックで賞金を受け取る"));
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

   /**
    * 賞金首の首を手に持って右クリックすると賞金を受け取れる。
    * 首を落とすだけで受け取る手段が無く、PDCに書いた賞金額が誰にも読まれていなかった。
    */
   @EventHandler(
      priority = EventPriority.NORMAL,
      ignoreCancelled = true
   )
   public void onClaimBounty(PlayerInteractEvent event) {
      if (event.getHand() != EquipmentSlot.HAND) {
         return;
      }

      if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
         return;
      }

      ItemStack head = event.getItem();
      if (head == null || head.getType() != Material.PLAYER_HEAD || !head.hasItemMeta()) {
         return;
      }

      Double bounty = head.getItemMeta().getPersistentDataContainer().get(this.bountyKey, PersistentDataType.DOUBLE);
      if (bounty == null) {
         return;
      }

      event.setCancelled(true);
      Player claimer = event.getPlayer();
      if (!Double.isFinite(bounty) || bounty <= 0.0) {
         claimer.sendMessage(Component.text("この首には賞金が設定されていません。", NamedTextColor.RED));
         return;
      }

      // 先にアイテムを減らしてから支払う。順序を逆にすると支払い後の例外で二重取得になりうる
      head.setAmount(head.getAmount() - 1);
      claimer.getInventory().setItemInMainHand(head.getAmount() > 0 ? head : null);
      EconomyHook.getEconomy().depositPlayer(claimer, bounty);
      claimer.sendMessage(
         MiniMessage.miniMessage().deserialize("<gold>[討伐] 賞金 <white>" + String.format("%,.0f", bounty) + "円</white> を受け取りました。")
      );
   }

   /**
    * ダメージを受けたら {@code /nation home} の詠唱をキャンセルする。
    *
    * <p>{@code ignoreCancelled = true} は外さないこと。domcore の DamageListener が
    * ダメージを打ち消すことがあり、通っていないダメージで詠唱まで切れると理不尽になる。
    */
   @EventHandler(
      ignoreCancelled = true
   )
   public void onHomeWarmupDamage(EntityDamageEvent event) {
      if (!(event.getEntity() instanceof Player player)) {
         return;
      }

      if (this.plugin.getNationManager().isHomeWarmingUp(player.getUniqueId())) {
         this.plugin.getNationManager().cancelHomeWarmup(player.getUniqueId(), "ダメージを受けたため移動をキャンセルしました。");
      }
   }
}
