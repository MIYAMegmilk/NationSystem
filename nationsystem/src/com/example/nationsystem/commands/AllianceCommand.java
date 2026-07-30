package com.example.nationsystem.commands;

import com.example.nationsystem.NationPlugin;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

public class AllianceCommand implements TabExecutor {
   private final NationPlugin plugin;

   public AllianceCommand(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @Override
   public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
      if (sender instanceof Player player) {
         if (args.length == 0) {
            player.sendMessage(Component.text("--- Alliance Commands ---", NamedTextColor.AQUA));
            player.sendMessage(Component.text("/alliance create [名前] | /alliance join | /alliance chat [文]", NamedTextColor.WHITE));
            return true;
         } else {
            String var6 = args[0].toLowerCase();
            switch (var6) {
               case "create":
                  if (args.length >= 2) {
                     this.plugin.getAllianceManager().createAlliance(player, args[1]);
                  } else {
                     this.plugin.getAllianceManager().prepareAllianceCreation(player);
                  }
                  break;
               case "invite":
                  if (args.length >= 2) {
                     this.plugin.getAllianceManager().inviteNation(player, args[1]);
                  }
                  break;
               case "join":
                  this.plugin.getGuiManager().openAllianceJoinMenu(player);
                  break;
               case "leave":
               case "disband":
                  this.plugin.getAllianceManager().leaveOrDisband(player);
                  break;
               case "chat":
                  if (args.length >= 2) {
                     String msg = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
                     this.plugin.getAllianceManager().sendAllianceChat(player, msg);
                  }
            }

            return true;
         }
      } else {
         return true;
      }
   }

   @Override
   public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
      return (List<String>)(args.length == 1 ? List.of("create", "invite", "join", "leave", "chat") : new ArrayList<>());
   }
}
