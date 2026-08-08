package com.example.nationsystem.commands;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.NationRole;
import com.example.nationsystem.models.RolePermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

/**
 * {@code /n role <sub>} の実装（v1.3 国家ロール機能）。
 *
 * <p>独立したコマンドではなく、{@link NationCommand} から {@code args[0] == "role"} のとき
 * 丸ごと委譲される。ロールは国民に対する機能なのでプレイヤー専用（委譲元で判定済み）。
 *
 * <p>閲覧（list / info）は国民なら誰でも、管理（作成・削除・権限設定・付与）は
 * 国家代表のみ。権限判定そのものは {@link com.example.nationsystem.managers.RoleManager} が持ち、
 * ここは入力の解釈と結果の表示だけを行う。
 */
public class RoleCommand {
   /** 代表だけが実行できるサブコマンド。並びはヘルプ・タブ補完にも使う。 */
   private static final List<String> LEADER_SUBS = List.of("create", "delete", "rename", "priority", "perm", "set", "unset", "preset");
   /** サブコマンド → ヘルプに出す構文。挿入順のまま表示する。 */
   private static final Map<String, String> USAGE_BY_SUB = new LinkedHashMap<>();

   static {
      USAGE_BY_SUB.put("list", "/n role list - ロールの一覧を表示");
      USAGE_BY_SUB.put("info", "/n role info <名前> - ロールの権限を表示");
      USAGE_BY_SUB.put("create", "/n role create <名前> [優先度] - ロールを作成（優先度は0〜999、省略時50）");
      USAGE_BY_SUB.put("delete", "/n role delete <名前> - ロールを削除（所属していた国民は無役になる）");
      USAGE_BY_SUB.put("rename", "/n role rename <旧名> <新名> - ロール名を変更");
      USAGE_BY_SUB.put("priority", "/n role priority <名前> <0-999> - 優先度を変更（大きいほど上位）");
      USAGE_BY_SUB.put("perm", "/n role perm <名前> add|remove <権限> - ロールの権限を追加・削除");
      USAGE_BY_SUB.put("set", "/n role set <プレイヤー> <名前> - 国民にロールを付与（オフライン可）");
      USAGE_BY_SUB.put("unset", "/n role unset <プレイヤー> - 国民のロールを解除");
      USAGE_BY_SUB.put("preset", "/n role preset - 既定ロール（大臣・騎士・市民）を作成");
   }

   private final NationPlugin plugin;

   public RoleCommand(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * {@code /n role ...} を処理する。{@code args[0]} は "role"。
    *
    * @return 常に true（構文誤りはヘルプを出して吸収する）
    */
   public boolean handle(Player player, String[] args) {
      // ここの拒否メッセージ3種は GUIListener の guardRoleScreen / guardRoleLeader が
      // 同じ文言を使っている。GUI とコマンドで言うことが変わると原因の切り分けができなくなるため、
      // 片方だけ直さないこと。
      // 機能フラグ（features.nation-roles）OFF の間はコマンド全体を閉じる。
      // 権限判定側は OFF でも v1.2 相当で動くが、編集だけできても混乱するだけなので。
      if (!this.plugin.getRoleManager().isEnabled()) {
         player.sendMessage(Component.text("この機能は現在無効です。", NamedTextColor.RED));
         return true;
      }

      int nationId = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nationId == -1) {
         player.sendMessage(Component.text("国家に所属していません。", NamedTextColor.RED));
         return true;
      }

      boolean leader = this.plugin.getNationManager().getNationByLeader(player.getUniqueId()) != null;
      if (args.length < 2) {
         this.sendHelp(player, leader);
         return true;
      }

      String sub = args[1].toLowerCase();
      if (LEADER_SUBS.contains(sub) && !leader) {
         player.sendMessage(Component.text("ロールの管理は国家代表のみ可能です。", NamedTextColor.RED));
         return true;
      }

      switch (sub) {
         case "list" -> this.handleList(player, nationId);
         case "info" -> this.handleInfo(player, nationId, args);
         case "create" -> this.handleCreate(player, nationId, args);
         case "delete" -> this.handleDelete(player, nationId, args);
         case "rename" -> this.handleRename(player, nationId, args);
         case "priority" -> this.handlePriority(player, nationId, args);
         case "perm" -> this.handlePerm(player, nationId, args);
         case "set" -> this.handleSet(player, nationId, args);
         case "unset" -> this.handleUnset(player, nationId, args);
         case "preset" -> this.handlePreset(player, nationId);
         default -> this.sendHelp(player, leader);
      }

      return true;
   }

   /** 立場に応じたサブだけを並べる。閲覧は国民全員、管理は代表だけに見せる。 */
   private void sendHelp(Player player, boolean leader) {
      player.sendMessage(Component.text("=== 国家ロール (/n role) ===", NamedTextColor.GOLD));

      for (Map.Entry<String, String> e : USAGE_BY_SUB.entrySet()) {
         if (leader || !LEADER_SUBS.contains(e.getKey())) {
            player.sendMessage(Component.text(" " + e.getValue(), NamedTextColor.GRAY));
         }
      }
   }

   private void handleList(Player player, int nationId) {
      List<NationRole> roles = this.plugin.getRoleManager().listRoles(nationId);
      if (roles.isEmpty()) {
         player.sendMessage(Component.text("この国家にロールはまだありません。/n role create か /n role preset で作成できます。", NamedTextColor.GRAY));
         return;
      }

      player.sendMessage(Component.text("=== ロール一覧（" + roles.size() + "件） ===", NamedTextColor.GOLD));

      for (NationRole role : roles) {
         player.sendMessage(
            Component.text(" " + role.name() + " (優先度 " + role.priority() + "): " + this.permsSummary(role), NamedTextColor.GRAY)
         );
      }
   }

   private void handleInfo(Player player, int nationId, String[] args) {
      if (args.length < 3) {
         this.sendUsage(player, "info");
         return;
      }

      NationRole role = this.plugin.getRoleManager().getRole(nationId, args[2]);
      if (role == null) {
         player.sendMessage(Component.text("ロール「" + args[2] + "」は存在しません。", NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text("=== ロール「" + role.name() + "」(優先度 " + role.priority() + ") ===", NamedTextColor.GOLD));

      for (RolePermission p : RolePermission.values()) {
         boolean has = role.has(p);
         player.sendMessage(Component.text(" " + (has ? "○" : "×") + " " + p.jp(), has ? NamedTextColor.GREEN : NamedTextColor.GRAY));
      }
   }

   private void handleCreate(Player player, int nationId, String[] args) {
      if (args.length < 3) {
         this.sendUsage(player, "create");
         return;
      }

      int priority = 50;
      if (args.length >= 4) {
         try {
            priority = Integer.parseInt(args[3]);
         } catch (NumberFormatException e) {
            player.sendMessage(Component.text("優先度は整数で指定してください: " + args[3], NamedTextColor.RED));
            return;
         }
      }

      String error = this.plugin.getRoleManager().createRole(nationId, args[2], priority);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text("ロール「" + args[2] + "」を作成しました（優先度 " + priority + "）。", NamedTextColor.GREEN));
   }

   private void handleDelete(Player player, int nationId, String[] args) {
      if (args.length < 3) {
         this.sendUsage(player, "delete");
         return;
      }

      String error = this.plugin.getRoleManager().deleteRole(nationId, args[2]);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text("ロール「" + args[2] + "」を削除しました。所属していた国民は無役になりました。", NamedTextColor.GREEN));
   }

   private void handleRename(Player player, int nationId, String[] args) {
      if (args.length < 4) {
         this.sendUsage(player, "rename");
         return;
      }

      String error = this.plugin.getRoleManager().renameRole(nationId, args[2], args[3]);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text("ロール「" + args[2] + "」を「" + args[3] + "」に改名しました。", NamedTextColor.GREEN));
   }

   private void handlePriority(Player player, int nationId, String[] args) {
      if (args.length < 4) {
         this.sendUsage(player, "priority");
         return;
      }

      int priority;
      try {
         priority = Integer.parseInt(args[3]);
      } catch (NumberFormatException e) {
         player.sendMessage(Component.text("優先度は整数で指定してください: " + args[3], NamedTextColor.RED));
         return;
      }

      String error = this.plugin.getRoleManager().setPriority(nationId, args[2], priority);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text("ロール「" + args[2] + "」の優先度を " + priority + " に変更しました。", NamedTextColor.GREEN));
   }

   private void handlePerm(Player player, int nationId, String[] args) {
      if (args.length < 5) {
         this.sendUsage(player, "perm");
         return;
      }

      String op = args[3].toLowerCase();
      if (!op.equals("add") && !op.equals("remove")) {
         this.sendUsage(player, "perm");
         return;
      }

      RolePermission perm = RolePermission.fromInput(args[4]);
      if (perm == null) {
         player.sendMessage(
            Component.text("権限「" + args[4] + "」は存在しません。指定できる権限: " + this.permNames(), NamedTextColor.RED)
         );
         return;
      }

      String error = op.equals("add")
         ? this.plugin.getRoleManager().addPerm(nationId, args[2], perm)
         : this.plugin.getRoleManager().removePerm(nationId, args[2], perm);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      if (op.equals("add")) {
         player.sendMessage(Component.text("ロール「" + args[2] + "」に権限「" + perm.jp() + "」を追加しました。", NamedTextColor.GREEN));
      } else {
         player.sendMessage(Component.text("ロール「" + args[2] + "」から権限「" + perm.jp() + "」を外しました。", NamedTextColor.GREEN));
      }
   }

   private void handleSet(Player player, int nationId, String[] args) {
      if (args.length < 4) {
         this.sendUsage(player, "set");
         return;
      }

      UUID target = this.resolveMember(nationId, args[2]);
      if (target == null) {
         this.sendNotMember(player, nationId, args[2]);
         return;
      }

      String error = this.plugin.getRoleManager().assignRole(nationId, target, args[3]);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text(args[2] + " にロール「" + args[3] + "」を付与しました。", NamedTextColor.GREEN));
   }

   private void handleUnset(Player player, int nationId, String[] args) {
      if (args.length < 3) {
         this.sendUsage(player, "unset");
         return;
      }

      UUID target = this.resolveMember(nationId, args[2]);
      if (target == null) {
         this.sendNotMember(player, nationId, args[2]);
         return;
      }

      String error = this.plugin.getRoleManager().unassignRole(nationId, target);
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      player.sendMessage(Component.text(args[2] + " のロールを解除しました。", NamedTextColor.GREEN));
   }

   private void handlePreset(Player player, int nationId) {
      // createPresets は他の書き込み系と違い、成功でも結果の文言を返す（null は返らない）。
      String result = this.plugin.getRoleManager().createPresets(nationId);
      boolean created = result.startsWith("プリセットロールを作成しました");
      player.sendMessage(Component.text(result, created ? NamedTextColor.GREEN : NamedTextColor.RED));
   }

   /**
    * タブ補完。{@code args[0]} は "role"。機能OFF・未所属には何も出さない。
    * 管理系のサブは代表にだけ見せる。
    */
   public List<String> complete(Player player, String[] args) {
      if (!this.plugin.getRoleManager().isEnabled()) {
         return new ArrayList<>();
      }

      int nationId = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nationId == -1) {
         return new ArrayList<>();
      }

      boolean leader = this.plugin.getNationManager().getNationByLeader(player.getUniqueId()) != null;
      if (args.length == 2) {
         List<String> subs = new ArrayList<>();

         for (String sub : USAGE_BY_SUB.keySet()) {
            if (leader || !LEADER_SUBS.contains(sub)) {
               subs.add(sub);
            }
         }

         return this.filterPrefix(subs, args[1]);
      }

      String sub = args[1].toLowerCase();
      if (LEADER_SUBS.contains(sub) && !leader) {
         return new ArrayList<>();
      }

      if (args.length == 3) {
         return switch (sub) {
            case "info", "delete", "rename", "priority", "perm" -> this.roleNames(nationId, args[2]);
            case "set", "unset" -> this.playerNames(args[2]);
            default -> new ArrayList<String>();
         };
      }

      if (args.length == 4) {
         return switch (sub) {
            case "perm" -> this.filterPrefix(List.of("add", "remove"), args[3]);
            case "set" -> this.roleNames(nationId, args[3]);
            default -> new ArrayList<String>();
         };
      }

      if (args.length == 5 && sub.equals("perm")) {
         List<String> names = new ArrayList<>();

         for (RolePermission p : RolePermission.values()) {
            names.add(p.jp());
         }

         return this.filterPrefix(names, args[4]);
      }

      return new ArrayList<>();
   }

   /**
    * 名前から自国の国民の UUID を引く。オフラインでもよい。
    *
    * <p>まず名前キャッシュで引き、外れたら国民一覧を総当たりする
    * （{@link com.example.nationsystem.managers.NationManager#kickMember} と同じ様式）。
    *
    * @return 自国の国民でなければ null
    */
   private UUID resolveMember(int nationId, String targetName) {
      List<UUID> members = this.plugin.getNationManager().getNationMembers(nationId);
      OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(targetName);
      if (cached != null && members.contains(cached.getUniqueId())) {
         return cached.getUniqueId();
      }

      for (UUID member : members) {
         String name = Bukkit.getOfflinePlayer(member).getName();
         if (name != null && name.equalsIgnoreCase(targetName)) {
            return member;
         }
      }

      return null;
   }

   private void sendNotMember(Player player, int nationId, String targetName) {
      Nation n = this.plugin.getNationManager().getNation(nationId);
      String nationName = n != null ? n.getName() : "ID:" + nationId;
      player.sendMessage(Component.text("「" + targetName + "」は国家「" + nationName + "」の国民ではありません。", NamedTextColor.RED));
   }

   /** ロールが持つ権限の日本語名を並べる。無ければ「権限無し」。 */
   private String permsSummary(NationRole role) {
      List<String> names = new ArrayList<>();

      for (RolePermission p : RolePermission.values()) {
         if (role.has(p)) {
            names.add(p.jp());
         }
      }

      return names.isEmpty() ? "権限無し" : String.join(", ", names);
   }

   /** 全権限の日本語名の一覧。エラーメッセージ用。 */
   private String permNames() {
      List<String> names = new ArrayList<>();

      for (RolePermission p : RolePermission.values()) {
         names.add(p.jp());
      }

      return String.join(", ", names);
   }

   private void sendUsage(Player player, String sub) {
      player.sendMessage(Component.text("使い方: " + USAGE_BY_SUB.get(sub), NamedTextColor.RED));
   }

   private List<String> roleNames(int nationId, String prefix) {
      List<String> names = new ArrayList<>();

      for (NationRole role : this.plugin.getRoleManager().listRoles(nationId)) {
         if (role.name().toLowerCase().startsWith(prefix.toLowerCase())) {
            names.add(role.name());
         }
      }

      return names;
   }

   private List<String> playerNames(String prefix) {
      List<String> names = new ArrayList<>();

      for (Player p : Bukkit.getOnlinePlayers()) {
         if (p.getName().toLowerCase().startsWith(prefix.toLowerCase())) {
            names.add(p.getName());
         }
      }

      return names;
   }

   private List<String> filterPrefix(List<String> options, String prefix) {
      List<String> out = new ArrayList<>();

      for (String option : options) {
         if (option.toLowerCase().startsWith(prefix.toLowerCase())) {
            out.add(option);
         }
      }

      return out;
   }
}
