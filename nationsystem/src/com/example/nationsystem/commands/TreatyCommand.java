package com.example.nationsystem.commands;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

public class TreatyCommand implements TabExecutor {
   private final NationPlugin plugin;

   public TreatyCommand(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @Override
   public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
      if (!(sender instanceof Player player)) {
         return true;
      } else {
         if (args.length >= 1) {
            String sub = args[0].toLowerCase();
            if (sub.equals("money") && args.length >= 2) {
               // parseDouble をそのまま呼ぶと数字以外で例外になり、コンソールにスタックトレースが出る
               try {
                  this.plugin.getTreatyManager().startNegotiation(player, Double.parseDouble(args[1]), false);
               } catch (NumberFormatException var8) {
                  player.sendMessage(Component.text("金額は数値で指定してください。", NamedTextColor.RED));
               }
            } else if (sub.equals("colony")) {
               this.plugin.getTreatyManager().startNegotiation(player, 0.0, true);
            } else if (sub.equals("accept")) {
               Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
               if (n != null) {
                  this.plugin.getTreatyManager().executeTreaty(n.getId(), true);
               }
            } else if (sub.equals("refuse")) {
               Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
               if (n != null) {
                  this.plugin.getTreatyManager().executeTreaty(n.getId(), false);
               }
            }
         }

         return true;
      }
   }

   @Override
   public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
      return (List<String>)(args.length == 1 ? List.of("money", "colony", "accept", "refuse") : new ArrayList<>());
   }
}
