package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.OccupationManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;

/**
 * 占領の旗（バナー）の設置・破壊を {@link OccupationManager} へ橋渡しする。
 *
 * <p>優先度は HIGHEST。旗の設置・破壊は敵国（防衛国）の領土で行われるため、
 * NORMAL の ProtectionListener に一度キャンセルされるのが正常系で、
 * 旗として受理できたものだけをここで通し直す。そのため {@code ignoreCancelled} は付けない。
 *
 * <p>登録時は WarManager → OccupationManager の順に生成してから
 * {@code new FlagListener(plugin, occupationManager)} を registerEvents する。
 */
public class FlagListener implements Listener {
   private final NationPlugin plugin;
   private final OccupationManager occupation;

   public FlagListener(NationPlugin plugin, OccupationManager occupation) {
      this.plugin = plugin;
      this.occupation = occupation;
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onBlockPlace(BlockPlaceEvent event) {
      Block block = event.getBlockPlaced();

      if (Tag.BANNERS.isTagged(block.getType())) {
         switch (this.occupation.handleBannerPlace(event.getPlayer(), block)) {
            case PLACED:
               // 保護によるキャンセルを上書きして旗を立てさせる（旗は戦争の正規手段）
               event.setCancelled(false);
               return;
            case DENIED:
               event.setCancelled(true);
               return;
            case IGNORED:
            default:
               // 占領と無関係なただのバナー。下の埋め殺し判定へ落とす
               break;
         }
      }

      // 進行中の旗の周囲 3x3x3 はブロック設置不可（埋め殺し禁止。確定版 §4）
      if (!event.isCancelled() && this.occupation.isNearActiveFlag(block)) {
         event.getPlayer().sendMessage(Component.text("旗の周囲にはブロックを設置できません。", NamedTextColor.RED));
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onBlockBreak(BlockBreakEvent event) {
      Block block = event.getBlock();
      if (!Tag.BANNERS.isTagged(block.getType())) {
         return;
      }

      // 旗ブロックの通常破壊は正規手段（ヒット制はコアだけ）。当事者による旗の破壊なら、
      // 保護によるキャンセルを上書きして通す。当事者でなければ何もしない（保護の判定のまま）
      if (this.occupation.handleBannerBreak(event.getPlayer(), block)) {
         event.setCancelled(false);
      }
   }
}
