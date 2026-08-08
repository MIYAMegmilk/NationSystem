package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.managers.CasusBelliManager;
import com.example.nationsystem.models.CasusBelli;
import com.example.nationsystem.models.Nation;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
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
   // 状態は全部 DB 側なので、ここで作っても NationPlugin に将来ぶら下がる共有インスタンスと食い違わない。
   private final CasusBelliManager casusBelliManager;

   public CombatListener(NationPlugin plugin) {
      this.plugin = plugin;
      this.bountyKey = new NamespacedKey(plugin, "bounty_amount");
      this.uuidKey = new NamespacedKey(plugin, "criminal_uuid");
      this.casusBelliManager = new CasusBelliManager(plugin);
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

      // ここから下は開戦事由（casus belli）の付与。上の首ドロップ処理には手を入れない。
      // 間接キル（溶岩・落下など getKiller() が null になるもの）を拾わないのは既知の制限（再設計 §5-10）。
      this.grantCasusBelliOnPk(victim, killer);
   }

   /**
    * 他国民による自国民 PK なら、被害国に加害国への開戦事由を付与する（再設計 §1-3, §4 事由）。
    *
    * <p>相互戦闘除外・デデュープ・在庫上限・帰化猶予・機能フラグの判定は
    * {@link CasusBelliManager#grantFromPk} が持つ。ここでは「別プレイヤーによるキルで、
    * 両者が別の国に所属している」ことだけを見る。
    */
   private void grantCasusBelliOnPk(Player victim, Player killer) {
      if (killer == null || killer.getUniqueId().equals(victim.getUniqueId())) {
         return;
      }

      int killerNationId = this.plugin.getNationManager().getPlayerNationId(killer.getUniqueId());
      int victimNationId = this.plugin.getNationManager().getPlayerNationId(victim.getUniqueId());
      if (killerNationId == -1 || victimNationId == -1 || killerNationId == victimNationId) {
         return;
      }

      int casusId = this.casusBelliManager.grantFromPk(killer.getUniqueId(), victim.getUniqueId(), killerNationId, victimNationId);
      if (casusId <= 0) {
         return;
      }

      CasusBelli casus = this.casusBelliManager.findById(casusId);
      String expires = casus != null ? casus.expiresAtDisplay() : "不明";
      Nation killerNation = this.plugin.getNationManager().getNation(killerNationId);
      String killerNationName = killerNation != null ? killerNation.getName() : "ID:" + killerNationId;
      Component msg = Component.text("[開戦事由] ", NamedTextColor.GOLD)
         .append(
            Component.text(
               "国民 " + victim.getName() + " が 国家「" + killerNationName + "」の " + killer.getName() + " に殺害されました。",
               NamedTextColor.WHITE
            )
         )
         .append(Component.text("「" + killerNationName + "」への開戦事由を獲得（期限 " + expires + "）", NamedTextColor.YELLOW));

      for (Player member : Bukkit.getOnlinePlayers()) {
         if (this.plugin.getNationManager().isPlayerInNation(member, victimNationId)) {
            member.sendMessage(msg);
         }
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
    * 相互戦闘除外のための PvP ダメージ履歴を記録する（再設計 §4 事由）。
    *
    * <p>対象はプレイヤー→プレイヤーの直接攻撃と、shooter がプレイヤーの矢・投擲物だけ。
    * 毎ダメージで呼ばれる hot path なので、非該当は即 return して Map 記録以上のことはしない。
    * MONITOR なのは判定材料を拾うだけでイベントの結果を変えないため。
    * {@code ignoreCancelled = true} は、domcore の DamageListener などが打ち消した
    * 「通っていないダメージ」を相互戦闘の証拠に数えないため。
    */
   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void onPvpDamage(EntityDamageByEntityEvent event) {
      if (!(event.getEntity() instanceof Player victim)) {
         return;
      }

      Player damager;
      if (event.getDamager() instanceof Player direct) {
         damager = direct;
      } else if (event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
         damager = shooter;
      } else {
         return;
      }

      if (damager.getUniqueId().equals(victim.getUniqueId())) {
         return;
      }

      this.casusBelliManager.recordPvpDamage(damager.getUniqueId(), victim.getUniqueId());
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
