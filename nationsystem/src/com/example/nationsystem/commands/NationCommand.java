package com.example.nationsystem.commands;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

public class NationCommand implements TabExecutor {
   private final NationPlugin plugin;
   private final AdminCommand adminCommand;
   private final RoleCommand roleCommand;

   public NationCommand(NationPlugin plugin, AdminCommand adminCommand) {
      this.plugin = plugin;
      this.adminCommand = adminCommand;
      this.roleCommand = new RoleCommand(plugin);
   }

   /**
    * 管理者向けサブコマンド（getfile / spawnnpc / deletenpc）を使えるか。
    *
    * <p>実行時の拒否とタブ補完の絞り込みで同じ判定を使うためにここへ出した。
    * 片方だけ直すと「補完には出るのに実行できない」が元どおりになる。
    */
   private static boolean isNationAdmin(CommandSender sender) {
      return sender.isOp() || sender.hasPermission("nation.admin");
   }

   @Override
   public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
      // admin はコンソールからも実行できるようにするため、Player 判定より前で委譲する。
      if (args.length >= 1 && args[0].equalsIgnoreCase("admin")) {
         return this.adminCommand.handle(sender, args);
      }

      if (!(sender instanceof Player player)) {
         return true;
      } else {
         if (args.length >= 1) {
            String sub = args[0].toLowerCase();
            // role は国民に対する機能なのでプレイヤー専用。admin と同じく丸ごと委譲する。
            if (sub.equals("role")) {
               return this.roleCommand.handle(player, args);
            }

            if (sub.equals("accept")) {
               this.plugin.getNationManager().handleInviteResponse(player, true);
               return true;
            }

            if (sub.equals("refuse")) {
               this.plugin.getNationManager().handleInviteResponse(player, false);
               return true;
            }

            if (sub.equals("leave")) {
               this.plugin.getNationManager().quitNation(player);
               return true;
            }

            if (sub.equals("kick")) {
               String error = this.plugin.getNationManager().kickMember(player, args.length >= 2 ? args[1] : null);
               if (error != null) {
                  player.sendMessage(Component.text(error, NamedTextColor.RED));
               }

               return true;
            }

            if (sub.equals("claim")) {
               String error = this.plugin.getNationManager().claimHere(player);
               if (error != null) {
                  player.sendMessage(Component.text(error, NamedTextColor.RED));
               }

               return true;
            }

            if (sub.equals("nexus")) {
               if (this.plugin.getNationManager().isAwaitingNexusMove(player)) {
                  this.plugin.getNationManager().cancelNexusMove(player);
               } else {
                  String error = this.plugin.getNationManager().startNexusMove(player);
                  if (error != null) {
                     player.sendMessage(Component.text(error, NamedTextColor.RED));
                  }
               }

               return true;
            }

            if (sub.equals("unclaim")) {
               String error = this.plugin.getNationManager().unclaimHere(player);
               if (error != null) {
                  player.sendMessage(Component.text(error, NamedTextColor.RED));
               }

               return true;
            }

            if (sub.equals("getfile")) {
               // 権限が無いときに黙って抜けると、打っても何も起きないコマンドになる。
               // タブ補完には出ていたので「使えない」と報告されていた（2026-08-10）。
               // 機密情報ファイルが無くても /nation だけでメニューは開けるので、それを案内する。
               if (!isNationAdmin(player)) {
                  player.sendMessage(Component.text("このコマンドは管理者専用です。", NamedTextColor.RED));
                  player.sendMessage(Component.text("国家管理メニューは /nation で開けます（機密情報ファイルは不要です）。", NamedTextColor.GRAY));
                  return true;
               }

               int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
               String nationName = nid != -1 ? this.plugin.getNationManager().getNation(nid).getName() : "管理者";
               player.getInventory().addItem(new ItemStack[]{this.plugin.getGuiManager().getConfidentialFile(nationName)});
               player.sendMessage(Component.text(nationName + "の機密情報ファイルを発行しました。", NamedTextColor.GREEN));
               return true;
            }

            // getfile と同じ理由で、権限が無いときは黙らずに断る
            if ((sub.equals("spawnnpc") || sub.equals("deletenpc")) && !player.isOp()) {
               player.sendMessage(Component.text("このコマンドは管理者専用です。", NamedTextColor.RED));
               return true;
            }

            if (sub.equals("spawnnpc") && player.isOp()) {
               Villager v = (Villager)player.getWorld().spawnEntity(player.getLocation(), EntityType.VILLAGER);
               v.customName(Component.text("国家役人", NamedTextColor.DARK_BLUE).decorate(TextDecoration.BOLD));
               v.setAI(false);
               v.setInvulnerable(true);
               return true;
            }

            if (sub.equals("deletenpc") && player.isOp()) {
               double radius = 3.0;
               int count = 0;

               for (Entity e : player.getNearbyEntities(radius, radius, radius)) {
                  if (e instanceof Villager v && v.customName() != null && PlainTextComponentSerializer.plainText().serialize(v.customName()).contains("国家役人")) {
                     v.remove();
                     count++;
                  }
               }

               player.sendMessage(Component.text(count + "体の国家役人を削除しました。", NamedTextColor.GREEN));
               return true;
            }

            if (sub.equals("list")) {
               player.sendMessage(Component.text("╔════════════════════════════════════╗", NamedTextColor.DARK_GRAY, TextDecoration.BOLD));

               for (Nation n : this.plugin.getNationManager().getAllNations()) {
                  String leader = Bukkit.getOfflinePlayer(n.getLeaderUUID()).getName();
                  int m = this.plugin.getNationManager().getMemberCount(n.getId());
                  player.sendMessage(
                     ((TextComponent)((TextComponent)((TextComponent)Component.text(" • ", NamedTextColor.YELLOW)
                                 .append(Component.text(n.getName(), NamedTextColor.WHITE, TextDecoration.BOLD)))
                              .append(Component.text(" [Lv." + n.getLevel() + "] | ", NamedTextColor.GRAY)))
                           .append(Component.text("\ud83d\udc65 " + m + "名 | ", NamedTextColor.WHITE)))
                        .append(Component.text(leader != null ? leader : "不明", NamedTextColor.GRAY))
                  );
               }

               player.sendMessage(Component.text("╚════════════════════════════════════╝", NamedTextColor.DARK_GRAY, TextDecoration.BOLD));
               return true;
            }

            if (sub.equals("war") && args.length >= 2) {
               String action = args[1].toLowerCase();
               if (action.equals("declare") && args.length >= 3) {
                  // 新フロー（1.5）ではルールを GUI で決めてから宣戦する。コマンド直宣戦は旧フローのみ
                  if (this.plugin.getConfigManager().warRulesGuiEnabled) {
                     player.sendMessage(Component.text("宣戦はルール設定込みで行います。「/n」でメニューを開き、宣戦布告から進めてください。", NamedTextColor.YELLOW));
                     return true;
                  }

                  this.plugin.getWarManager().requestWar(player, args[2]);
                  return true;
               }

               if (action.equals("accept")) {
                  // 新フローの宣戦提案（DB）があればそちらを承諾。無ければ旧フローの申請を承諾
                  Nation myNation = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
                  if (myNation != null && this.plugin.getWarManager().getPendingProposal(myNation.getId()) != null) {
                     this.plugin.getWarManager().acceptProposal(player);
                  } else {
                     this.plugin.getWarManager().acceptWar(player);
                  }

                  return true;
               }

               if (action.equals("refuse")) {
                  Nation myNation = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
                  if (myNation != null && this.plugin.getWarManager().getPendingProposal(myNation.getId()) != null) {
                     this.plugin.getWarManager().refuseProposal(player);
                  } else {
                     this.plugin.getWarManager().refuseWar(player);
                  }

                  return true;
               }

               if (action.equals("forceend") && args.length >= 3 && player.isOp()) {
                  this.plugin.getWarManager().forceEndWar(player, args[2]);
                  return true;
               }
            }

            if (sub.equals("create") && args.length >= 2) {
               // 通常の建国は役所窓口で建国用ビーコンを購入する導線。
               // このコマンドは費用もビーコンも要らないため、管理者専用にしておく
               if (!player.isOp() && !player.hasPermission("nation.admin")) {
                  player.sendMessage(Component.text("建国は役所窓口の「建国用ビーコン」から行ってください。", NamedTextColor.RED));
                  return true;
               }

               this.plugin.getNationManager().createNation(player, args[1], player.getLocation());
               return true;
            }

            if (sub.equals("name")) {
               // 国名に空白を許すため、2番目以降の引数を全部つなぐ。
               // 前後の空白は renameNation 側で落とす
               if (args.length < 2) {
                  player.sendMessage(Component.text("使い方: /nation name <新しい国名>", NamedTextColor.YELLOW));
                  return true;
               }

               String newName = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
               String error = this.plugin.getNationManager().renameNation(player, newName);
               if (error != null) {
                  player.sendMessage(Component.text(error, NamedTextColor.RED));
               } else {
                  player.sendMessage(Component.text("国名を変更しました。", NamedTextColor.GREEN));
               }

               return true;
            }

            if (sub.equals("delete")) {
               this.plugin.getNationManager().requestDeleteNation(player);
               return true;
            }

            if (sub.equals("home")) {
               this.teleportHome(player);
               return true;
            }

            if (sub.equals("invite") && args.length >= 2) {
               Player target = Bukkit.getPlayer(args[1]);
               if (target != null) {
                  this.plugin.getNationManager().sendCitizenInvite(player, target);
               } else {
                  player.sendMessage(Component.text("そのプレイヤーは見つかりません。", NamedTextColor.RED));
               }

               return true;
            }
         } else {
            this.plugin.getGuiManager().openMainMenu(player);
         }

         return true;
      }
   }

   /**
    * 所属国のコアへテレポートする。
    *
    * <p>即時ではなく詠唱を挟む。5秒待つ間に動くかダメージを受けるとキャンセルされる。
    * ここでは飛べない理由だけを先に見て、行き先の組み立てとテレポートは
    * {@link com.example.nationsystem.managers.NationManager#startHomeWarmup} 側で行う。
    * 詠唱中にコアが移設されることがあるので、行き先を先に決めてはいけない。
    */
   private void teleportHome(Player player) {
      int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nid == -1) {
         player.sendMessage(Component.text("あなたは国家に所属していません。", NamedTextColor.RED));
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nid);
      if (n == null || n.getCoreLocation() == null || n.getCoreLocation().getWorld() == null) {
         player.sendMessage(Component.text("国家の中心が見つかりません。ワールドが読み込まれていない可能性があります。", NamedTextColor.RED));
         return;
      }

      this.plugin.getNationManager().startHomeWarmup(player);
   }

   @Override
   public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
      if (args.length >= 2 && args[0].equalsIgnoreCase("admin")) {
         return this.adminCommand.complete(sender, args);
      }

      // role 配下の補完は RoleCommand 側で絞る（機能フラグ・所属・代表かどうか）。
      if (args.length >= 2 && args[0].equalsIgnoreCase("role")) {
         return sender instanceof Player player ? this.roleCommand.complete(player, args) : new ArrayList<>();
      }

      if (args.length == 1) {
         String prefix = args[0].toLowerCase();
         // 管理者専用のものは持っている人にだけ見せる。補完に出ているのに
         // 押しても何も起きない、という状態を作らないため（2026-08-10）
         List<String> subs = new ArrayList<>(
            List.of(
               "create", "delete", "home", "list", "name", "war", "claim", "unclaim", "nexus", "accept", "refuse",
               "leave", "invite", "kick", "role"
            )
         );
         if (isNationAdmin(sender)) {
            subs.addAll(List.of("getfile", "spawnnpc", "deletenpc"));
         }

         List<String> matched = new ArrayList<>();

         for (String s : subs) {
            if (s.startsWith(prefix)) {
               matched.add(s);
            }
         }

         // admin は権限を持つ人にだけ見せる（各サブの権限は AdminCommand.complete 側で絞る）
         if ("admin".startsWith(prefix) && sender.hasPermission("nation.admin")) {
            matched.add("admin");
         }

         return matched;
      } else if (args.length == 2 && args[0].equalsIgnoreCase("war")) {
         return List.of("declare", "accept", "refuse", "forceend");
      } else if (args.length == 2 && args[0].equalsIgnoreCase("invite")) {
         List<String> names = new ArrayList<>();

         for (Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
         }

         return names;
      } else if (args.length == 2 && args[0].equalsIgnoreCase("kick")) {
         // 自国の国民だけを出す。オフラインの国民も除名できるので、オンライン一覧では足りない。
         List<String> names = new ArrayList<>();
         if (!(sender instanceof Player player)) {
            return names;
         }

         Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
         if (n == null) {
            return names;
         }

         String prefix = args[1].toLowerCase();

         for (java.util.UUID member : this.plugin.getNationManager().getNationMembers(n.getId())) {
            if (member.equals(player.getUniqueId())) {
               continue;
            }

            String name = Bukkit.getOfflinePlayer(member).getName();
            if (name != null && name.toLowerCase().startsWith(prefix)) {
               names.add(name);
            }
         }

         return names;
      } else {
         return new ArrayList<>();
      }
   }
}
