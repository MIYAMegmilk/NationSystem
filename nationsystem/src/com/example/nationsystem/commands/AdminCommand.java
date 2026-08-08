package com.example.nationsystem.commands;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.CasusBelliManager;
import com.example.nationsystem.models.CasusBelli;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.NationRole;
import com.example.nationsystem.models.RolePermission;
import com.example.nationsystem.models.War;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /n admin <sub>} の実装（2026-08-07 設計書参照）。
 *
 * <p>独立したコマンドではなく、{@link NationCommand} から {@code args[0] == "admin"} のとき
 * 丸ごと委譲される。コンソールからも実行できるよう {@link CommandSender} のまま受け取る
 * （tp / nexus などプレイヤー前提のサブだけ個別に弾く）。
 *
 * <p>権限は {@code nation.admin.<node>}（親 {@code nation.admin}、default: op。plugin.yml の
 * permissions ブロックで children 定義）。実行時フラグ {@code admin.enabled} が false のときは
 * 袋小路防止のため {@code reload} だけを通す。
 *
 * <p>変更系（treasury / debt / setlevel / setleader / member / config set / disband / resync）は
 * すべて {@link com.example.nationsystem.managers.AdminAudit#record} で前後の値ごと記録する。
 */
public class AdminCommand {
   /** サブコマンド → 権限ノード末尾。ヘルプとタブ補完の並びにも使うので挿入順を保持する。 */
   private static final Map<String, String> NODE_BY_SUB = new LinkedHashMap<>();
   /** サブコマンド → ヘルプに出す構文。並びは NODE_BY_SUB と揃える。 */
   private static final Map<String, String> USAGE_BY_SUB = new LinkedHashMap<>();

   static {
      NODE_BY_SUB.put("reload", "reload");
      NODE_BY_SUB.put("resync", "resync");
      NODE_BY_SUB.put("info", "info");
      NODE_BY_SUB.put("tp", "tp");
      NODE_BY_SUB.put("nexus", "nexus");
      NODE_BY_SUB.put("treasury", "treasury");
      NODE_BY_SUB.put("debt", "treasury");
      NODE_BY_SUB.put("setlevel", "level");
      NODE_BY_SUB.put("setleader", "leader");
      NODE_BY_SUB.put("member", "member");
      NODE_BY_SUB.put("config", "config");
      NODE_BY_SUB.put("role", "role");
      NODE_BY_SUB.put("casus", "casus");
      NODE_BY_SUB.put("war", "war");
      NODE_BY_SUB.put("disband", "disband");
      USAGE_BY_SUB.put("reload", "/n admin reload - config・連合を読み直す（フラグに関係なく常に使える）");
      USAGE_BY_SUB.put("resync", "/n admin resync - 国家・領土・連合のキャッシュを DB から読み直す");
      USAGE_BY_SUB.put("info", "/n admin info <国名> - DB の最新値を表示");
      USAGE_BY_SUB.put("tp", "/n admin tp <国名> - その国のコアへテレポート");
      USAGE_BY_SUB.put("nexus", "/n admin nexus <国名> - 管理者用の国家操作メニューを開く");
      USAGE_BY_SUB.put("treasury", "/n admin treasury give|take|set <国名> <額> - 国庫の増減・設定");
      USAGE_BY_SUB.put("debt", "/n admin debt set <国名> <額> - 借金の設定");
      USAGE_BY_SUB.put("setlevel", "/n admin setlevel <国名> <1-10> - レベルの設定");
      USAGE_BY_SUB.put("setleader", "/n admin setleader <国名> <プレイヤー> - 代表の交代（オフライン可）");
      USAGE_BY_SUB.put("member", "/n admin member remove <プレイヤー> - 所属からの強制除名");
      USAGE_BY_SUB.put("config", "/n admin config list|get|set <key> [値] - この鯖だけの設定上書き");
      USAGE_BY_SUB.put("role", "/n admin role <国名> list|sweep - ロールの一覧表示・孤児ロールの掃除");
      USAGE_BY_SUB.put("casus", "/n admin casus grant <国名> against <国名> <理由>|confirm|list [国名]|revoke <ID> - 開戦事由の付与・剥奪");
      USAGE_BY_SUB.put(
         "war",
         "/n admin war freeze <on|off> <理由>|forceend <国名> <rollback|keep>|rollback <warId>|revert-territory <warId>|flags - 戦争の緊急停止・強制終了・巻き戻し"
      );
      USAGE_BY_SUB.put("disband", "/n admin disband <国名> - 強制解散（confirm 付きで実行）");
   }

   /** casus grant の確認待ちの有効時間（ミリ秒）。過ぎたら confirm しても付与しない。 */
   private static final long CASUS_CONFIRM_WINDOW_MILLIS = 30_000L;

   private final NationPlugin plugin;
   private final CasusBelliManager casusBelliManager;
   /**
    * casus grant の確認待ち。キーは実行者名（コンソールは "CONSOLE"）。
    * メモリ保持なので鯖をまたいだ confirm はできないが、grant と confirm を同じ鯖で打つだけなので困らない。
    */
   private final Map<String, AdminCommand.PendingCasusGrant> pendingCasusGrants = new HashMap<>();

   public AdminCommand(NationPlugin plugin) {
      this.plugin = plugin;
      this.casusBelliManager = new CasusBelliManager(plugin);
   }

   /**
    * {@code /n admin ...} を処理する。{@code args[0]} は "admin"。
    *
    * @return 常に true（構文誤りはヘルプを出して吸収する）
    */
   public boolean handle(CommandSender sender, String[] args) {
      if (args.length < 2) {
         this.sendHelp(sender);
         return true;
      }

      String sub = args[1].toLowerCase();
      String node = NODE_BY_SUB.get(sub);
      if (node == null) {
         this.sendHelp(sender);
         return true;
      }

      if (!sender.hasPermission("nation.admin." + node)) {
         sender.sendMessage(Component.text("このコマンドを実行する権限がありません。", NamedTextColor.RED));
         return true;
      }

      // 実行時フラグで殺せる逃げ道。ただし reload だけは常に通す（false にしたまま
      // 戻す手段まで殺すと再起動するしかなくなる。設計書の袋小路防止）。
      if (!this.plugin.getConfigManager().adminEnabled && !sub.equals("reload")) {
         sender.sendMessage(
            Component.text("管理コマンドは現在無効です（admin.enabled=false）。/n admin reload だけは実行できます。", NamedTextColor.RED)
         );
         return true;
      }

      switch (sub) {
         case "reload" -> this.handleReload(sender);
         case "resync" -> this.handleResync(sender);
         case "info" -> this.handleInfo(sender, args);
         case "tp" -> this.handleTp(sender, args);
         case "nexus" -> this.handleNexus(sender, args);
         case "treasury" -> this.handleTreasury(sender, args);
         case "debt" -> this.handleDebt(sender, args);
         case "setlevel" -> this.handleSetLevel(sender, args);
         case "setleader" -> this.handleSetLeader(sender, args);
         case "member" -> this.handleMember(sender, args);
         case "config" -> this.handleConfig(sender, args);
         case "role" -> this.handleRole(sender, args);
         case "casus" -> this.handleCasus(sender, args);
         case "war" -> this.handleWar(sender, args);
         case "disband" -> this.handleDisband(sender, args);
         default -> this.sendHelp(sender);
      }

      return true;
   }

   /** 保持している権限のサブだけを並べる。フラグの現在値も出す（設計書のヘルプ仕様）。 */
   private void sendHelp(CommandSender sender) {
      List<Component> lines = new ArrayList<>();

      for (Map.Entry<String, String> e : USAGE_BY_SUB.entrySet()) {
         if (sender.hasPermission("nation.admin." + NODE_BY_SUB.get(e.getKey()))) {
            lines.add(Component.text(" " + e.getValue(), NamedTextColor.GRAY));
         }
      }

      if (lines.isEmpty()) {
         sender.sendMessage(Component.text("このコマンドを実行する権限がありません。", NamedTextColor.RED));
         return;
      }

      sender.sendMessage(Component.text("=== 管理コマンド (/n admin) ===", NamedTextColor.GOLD));
      lines.forEach(sender::sendMessage);
      sender.sendMessage(this.flagLine());
   }

   /** 実行時フラグの現在値。ヘルプと reload 後に出す。 */
   private Component flagLine() {
      return Component.text(
         "フラグ: admin.enabled=" + this.plugin.getConfigManager().adminEnabled
            + " / features.nexus-levelup=" + this.plugin.getConfigManager().nexusLevelupEnabled
            + " / features.visitor-nexus=" + this.plugin.getConfigManager().visitorNexusEnabled,
         NamedTextColor.DARK_GRAY
      );
   }

   private void handleReload(CommandSender sender) {
      this.plugin.getConfigManager().load();
      this.plugin.getAllianceManager().load();
      sender.sendMessage(Component.text("config（admin-overrides 込み）と連合を読み直しました。", NamedTextColor.GREEN));
      sender.sendMessage(this.flagLine());
   }

   private void handleResync(CommandSender sender) {
      // 影響範囲を先に断っておく。他鯖のキャッシュまでは直せないし、国家数によっては重い。
      sender.sendMessage(
         Component.text("この鯖のキャッシュのみを DB から読み直します。国家数によっては数秒固まる可能性があります。", NamedTextColor.YELLOW)
      );
      // awaiting 系 Map には触れない（入力待ちのプレイヤーを巻き添えにしない。設計書参照）。
      this.plugin.getNationManager().load();
      this.plugin.getTerritoryManager().reload();
      this.plugin.getAllianceManager().load();
      this.plugin.getRoleManager().clearCaches();
      this.plugin.getAdminAudit().record(sender, "RESYNC", 0, null, null);
      sender.sendMessage(Component.text("再同期が完了しました。", NamedTextColor.GREEN));
   }

   private void handleInfo(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.sendUsage(sender, "info");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      // キャッシュではなく DB の最新値を見せる。他鯖で動いた入出金・レベルアップを拾うため。
      Nation fresh = this.plugin.getNationManager().reloadNation(n.getId());
      if (fresh == null) {
         sender.sendMessage(Component.text("国家「" + n.getName() + "」は既に解散しています（DB に行がありません）。", NamedTextColor.RED));
         return;
      }

      String leader = Bukkit.getOfflinePlayer(fresh.getLeaderUUID()).getName();
      String parent = "無し（独立国）";
      if (fresh.getParentNationId() != -1) {
         Nation p = this.plugin.getNationManager().getNation(fresh.getParentNationId());
         parent = p != null ? p.getName() : "ID:" + fresh.getParentNationId() + "（この鯖から見えない国）";
      }

      sender.sendMessage(Component.text("=== 国家「" + fresh.getName() + "」(ID: " + fresh.getId() + ") ===", NamedTextColor.GOLD));
      sender.sendMessage(Component.text(" レベル: Lv." + fresh.getLevel(), NamedTextColor.WHITE));
      sender.sendMessage(Component.text(" 国庫: " + this.yen(fresh.getBalance()) + " / 借金: " + this.yen(fresh.getDebt()), NamedTextColor.WHITE));
      sender.sendMessage(
         Component.text(
            " 国民: " + this.plugin.getNationManager().getMemberCount(fresh.getId()) + "名 / 領土: "
               + this.plugin.getTerritoryManager().getChunkCount(fresh.getId()) + "チャンク",
            NamedTextColor.WHITE
         )
      );
      sender.sendMessage(Component.text(" 親国: " + parent, NamedTextColor.WHITE));
      sender.sendMessage(Component.text(" 代表: " + (leader != null ? leader : "不明"), NamedTextColor.WHITE));
   }

   private void handleTp(CommandSender sender, String[] args) {
      if (!(sender instanceof Player player)) {
         sender.sendMessage(Component.text("このコマンドはゲーム内からのみ実行できます。", NamedTextColor.RED));
         return;
      }

      if (args.length < 3) {
         this.sendUsage(sender, "tp");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      Location core = n.getCoreLocation();
      // world が null = コアのワールドがこの鯖に無い（3鯖で DB を共有しているため起こる）。
      if (core == null || core.getWorld() == null) {
         player.sendMessage(Component.text("このサーバーにはそのワールドがありません。該当の鯖で実行してください。", NamedTextColor.RED));
         return;
      }

      player.teleport(core.clone().add(0.5, 1.0, 0.5));
      player.sendMessage(Component.text("国家「" + n.getName() + "」のコアへテレポートしました。", NamedTextColor.GREEN));
   }

   private void handleNexus(CommandSender sender, String[] args) {
      if (!(sender instanceof Player player)) {
         sender.sendMessage(Component.text("このコマンドはゲーム内からのみ実行できます。", NamedTextColor.RED));
         return;
      }

      if (args.length < 3) {
         this.sendUsage(sender, "nexus");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      this.plugin.getGuiManager().openAdminNationMenu(player, n.getId());
   }

   private void handleTreasury(CommandSender sender, String[] args) {
      if (args.length < 5) {
         this.sendUsage(sender, "treasury");
         return;
      }

      String op = args[2].toLowerCase();
      if (!op.equals("give") && !op.equals("take") && !op.equals("set")) {
         this.sendUsage(sender, "treasury");
         return;
      }

      Nation n = this.resolveNation(sender, args[3]);
      if (n == null) {
         return;
      }

      // set は 0円（リセット）を許す。give / take の 0 は無意味なので弾く。
      Double amount = this.parseAmount(sender, args[4], op.equals("set"));
      if (amount == null) {
         return;
      }

      // 前後の値を出すため、書く前に DB の現在値へ揃える（キャッシュは他鯖の分だけ古い）。
      Nation before = this.plugin.getNationManager().reloadNation(n.getId());
      if (before == null) {
         sender.sendMessage(Component.text("国家「" + n.getName() + "」は既に解散しています（DB に行がありません）。", NamedTextColor.RED));
         return;
      }

      double beforeBalance = before.getBalance();
      boolean ok = switch (op) {
         case "give" -> this.plugin.getNationManager().applyBalanceDelta(n.getId(), amount);
         case "take" -> this.plugin.getNationManager().applyBalanceDelta(n.getId(), -amount);
         default -> this.plugin.getNationManager().setBalanceAbsolute(n.getId(), amount);
      };
      if (!ok) {
         sender.sendMessage(Component.text("国庫の更新に失敗しました。コンソールのログを確認してください。", NamedTextColor.RED));
         return;
      }

      Nation after = this.plugin.getNationManager().getNation(n.getId());
      double afterBalance = after != null ? after.getBalance() : beforeBalance;
      String detail = "balance " + this.yen(beforeBalance) + " -> " + this.yen(afterBalance) + "（" + op + " " + this.yen(amount) + "）";
      sender.sendMessage(
         Component.text("国家「" + n.getName() + "」の国庫: 前: " + this.yen(beforeBalance) + " → 後: " + this.yen(afterBalance), NamedTextColor.GREEN)
      );
      this.plugin.getAdminAudit().record(sender, "TREASURY_" + op.toUpperCase(), n.getId(), n.getName(), detail);
   }

   private void handleDebt(CommandSender sender, String[] args) {
      if (args.length < 5 || !args[2].equalsIgnoreCase("set")) {
         this.sendUsage(sender, "debt");
         return;
      }

      Nation n = this.resolveNation(sender, args[3]);
      if (n == null) {
         return;
      }

      // 0円を許す。強制解散の前に借金を消す用途がまさにこれ（設計書「強制解散が借金で止まる」）。
      Double amount = this.parseAmount(sender, args[4], true);
      if (amount == null) {
         return;
      }

      Nation before = this.plugin.getNationManager().reloadNation(n.getId());
      if (before == null) {
         sender.sendMessage(Component.text("国家「" + n.getName() + "」は既に解散しています（DB に行がありません）。", NamedTextColor.RED));
         return;
      }

      double beforeDebt = before.getDebt();
      if (!this.plugin.getNationManager().setDebtAbsolute(n.getId(), amount)) {
         sender.sendMessage(Component.text("借金の更新に失敗しました。コンソールのログを確認してください。", NamedTextColor.RED));
         return;
      }

      Nation after = this.plugin.getNationManager().getNation(n.getId());
      double afterDebt = after != null ? after.getDebt() : beforeDebt;
      sender.sendMessage(
         Component.text("国家「" + n.getName() + "」の借金: 前: " + this.yen(beforeDebt) + " → 後: " + this.yen(afterDebt), NamedTextColor.GREEN)
      );
      this.plugin.getAdminAudit()
         .record(sender, "DEBT_SET", n.getId(), n.getName(), "debt " + this.yen(beforeDebt) + " -> " + this.yen(afterDebt));
   }

   private void handleSetLevel(CommandSender sender, String[] args) {
      if (args.length < 4) {
         this.sendUsage(sender, "setlevel");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      int level;
      try {
         level = Integer.parseInt(args[3]);
      } catch (NumberFormatException e) {
         sender.sendMessage(Component.text("レベルは整数で指定してください: " + args[3], NamedTextColor.RED));
         return;
      }

      if (level < 1 || level > 10) {
         sender.sendMessage(Component.text("レベルは 1〜10 の範囲で指定してください。", NamedTextColor.RED));
         return;
      }

      Nation before = this.plugin.getNationManager().reloadNation(n.getId());
      if (before == null) {
         sender.sendMessage(Component.text("国家「" + n.getName() + "」は既に解散しています（DB に行がありません）。", NamedTextColor.RED));
         return;
      }

      int beforeLevel = before.getLevel();
      if (!this.plugin.getNationManager().setLevelAbsolute(n.getId(), level)) {
         sender.sendMessage(Component.text("レベルの更新に失敗しました。コンソールのログを確認してください。", NamedTextColor.RED));
         return;
      }

      sender.sendMessage(
         Component.text("国家「" + n.getName() + "」のレベル: 前: Lv." + beforeLevel + " → 後: Lv." + level, NamedTextColor.GREEN)
      );
      // 国民数上限のチェックは無視して書くが、60秒ごとの capCheckTask は止めていない。
      sender.sendMessage(
         Component.text("※国民数がこのレベルの上限に足りない場合、次の自動チェックで降格されることがあります。", NamedTextColor.YELLOW)
      );
      this.plugin.getAdminAudit()
         .record(sender, "SETLEVEL", n.getId(), n.getName(), "level " + beforeLevel + " -> " + level);
   }

   private void handleSetLeader(CommandSender sender, String[] args) {
      if (args.length < 4) {
         this.sendUsage(sender, "setleader");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      // オフラインでも交代できるよう、名前から UUID を引く。未ログインの名前でも UUID 自体は
      // 返るが、その場合は adminSetLeader の所属チェック（DB 参照）で弾かれる。
      UUID newLeader = Bukkit.getOfflinePlayer(args[3]).getUniqueId();
      String beforeLeader = Bukkit.getOfflinePlayer(n.getLeaderUUID()).getName();
      String error = this.plugin.getNationManager().adminSetLeader(n.getId(), newLeader);
      if (error != null) {
         sender.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      sender.sendMessage(Component.text("国家「" + n.getName() + "」の代表を " + args[3] + " に交代しました。", NamedTextColor.GREEN));
      this.plugin.getAdminAudit()
         .record(sender, "SETLEADER", n.getId(), n.getName(), "leader " + (beforeLeader != null ? beforeLeader : "不明") + " -> " + args[3]);
   }

   private void handleMember(CommandSender sender, String[] args) {
      if (args.length < 4 || !args[2].equalsIgnoreCase("remove")) {
         this.sendUsage(sender, "member");
         return;
      }

      UUID target = Bukkit.getOfflinePlayer(args[3]).getUniqueId();
      int nationId = this.plugin.getNationManager().getPlayerNationId(target);
      if (nationId == -1) {
         sender.sendMessage(Component.text("プレイヤー「" + args[3] + "」はどの国家にも所属していません。", NamedTextColor.RED));
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nationId);
      String nationName = n != null ? n.getName() : "ID:" + nationId;
      // 代表を外すと国が無主のまま残る。先に交代させる導線へ倒す。
      if (n != null && n.getLeaderUUID().equals(target)) {
         sender.sendMessage(
            Component.text(args[3] + " は国家「" + nationName + "」の代表です。先に /n admin setleader で代表を交代してください。", NamedTextColor.RED)
         );
         return;
      }

      if (!this.plugin.getNationManager().detachMember(target, nationId)) {
         sender.sendMessage(Component.text("所属の解除に失敗しました。コンソールのログを確認してください。", NamedTextColor.RED));
         return;
      }

      // 通常の除名（kickMember）と同じく、人数減でレベル上限を割っていないかを見せる。
      this.plugin.getNationManager().checkCapOnMemberChange(nationId);
      sender.sendMessage(Component.text(args[3] + " を国家「" + nationName + "」から除名しました。", NamedTextColor.GREEN));
      this.plugin.getAdminAudit()
         .record(sender, "MEMBER_REMOVE", nationId, n != null ? n.getName() : null, "player " + args[3] + " (" + target + ")");
   }

   private void handleConfig(CommandSender sender, String[] args) {
      String op = args.length >= 3 ? args[2].toLowerCase() : "";
      switch (op) {
         case "list" -> {
            sender.sendMessage(Component.text("=== 変更できる設定（この鯖の実効値） ===", NamedTextColor.GOLD));

            for (String key : this.plugin.getConfigManager().listKeys()) {
               sender.sendMessage(Component.text(" " + key + " = " + this.plugin.getConfigManager().getEffective(key), NamedTextColor.GRAY));
            }
         }
         case "get" -> {
            if (args.length < 4) {
               this.sendUsage(sender, "config");
               return;
            }

            String value = this.plugin.getConfigManager().getEffective(args[3]);
            if (value == null) {
               sender.sendMessage(
                  Component.text("そのキーは変更対象外です: " + args[3] + "（/n admin config list で一覧を確認）", NamedTextColor.RED)
               );
               return;
            }

            sender.sendMessage(Component.text(args[3] + " = " + value, NamedTextColor.GRAY));
         }
         case "set" -> {
            if (args.length < 5) {
               this.sendUsage(sender, "config");
               return;
            }

            String before = this.plugin.getConfigManager().getEffective(args[3]);
            String error = this.plugin.getConfigManager().setOverride(args[3], args[4]);
            if (error != null) {
               sender.sendMessage(Component.text(error, NamedTextColor.RED));
               return;
            }

            String after = this.plugin.getConfigManager().getEffective(args[3]);
            sender.sendMessage(Component.text(args[3] + " を " + after + " に設定しました（前: " + before + "）。", NamedTextColor.GREEN));
            // 書き先は admin-overrides.yml なので効くのはこの鯖だけ。言わないと同期済みだと誤解される。
            sender.sendMessage(
               Component.text("※この設定はこの鯖にだけ効きます。hub / main / sigen それぞれで実行が必要です。", NamedTextColor.YELLOW)
            );
            this.plugin.getAdminAudit().record(sender, "CONFIG_SET", 0, null, args[3] + " " + before + " -> " + after);
         }
         default -> this.sendUsage(sender, "config");
      }
   }

   private void handleRole(CommandSender sender, String[] args) {
      if (args.length < 4) {
         this.sendUsage(sender, "role");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      // 機能フラグ（features.nation-roles）はあえて見ない。段階ロールアウトで
      // 点灯前に状態を確認したり、点灯後に切っても孤児を掃除できるようにするため。
      switch (args[3].toLowerCase()) {
         case "list" -> {
            List<NationRole> roles = this.plugin.getRoleManager().listRoles(n.getId());
            if (roles.isEmpty()) {
               sender.sendMessage(Component.text("国家「" + n.getName() + "」にロールはありません。", NamedTextColor.GRAY));
               return;
            }

            sender.sendMessage(Component.text("=== 国家「" + n.getName() + "」のロール（" + roles.size() + "件） ===", NamedTextColor.GOLD));

            for (NationRole role : roles) {
               List<String> perms = new ArrayList<>();

               for (RolePermission p : RolePermission.values()) {
                  if (role.has(p)) {
                     perms.add(p.jp());
                  }
               }

               sender.sendMessage(
                  Component.text(
                     " " + role.name() + " (優先度 " + role.priority() + "): " + (perms.isEmpty() ? "権限無し" : String.join(", ", perms)),
                     NamedTextColor.GRAY
                  )
               );
            }
         }
         case "sweep" -> {
            int fixed = this.plugin.getRoleManager().sweepOrphans(n.getId());
            sender.sendMessage(Component.text("国家「" + n.getName() + "」の孤児ロールを掃除しました: " + fixed + "件", NamedTextColor.GREEN));
            this.plugin.getAdminAudit().record(sender, "ROLE_SWEEP", n.getId(), n.getName(), "cleaned=" + fixed);
         }
         default -> this.sendUsage(sender, "role");
      }
   }

   /**
    * {@code /n admin casus ...} — 開戦事由の手動付与・一覧・剥奪（再設計 §5 OP 誤用対策）。
    *
    * <p>grant は「どちらの国が宣戦できるようになるのか」の取り違えが最も危ないので、
    * {@code against} を必須にして向きを明示させ、さらに30秒以内の confirm を挟む
    * （disband の国名2回入力と同じ思想の二段確認）。
    */
   private void handleCasus(CommandSender sender, String[] args) {
      String op = args.length >= 3 ? args[2].toLowerCase() : "";
      switch (op) {
         case "grant" -> this.handleCasusGrant(sender, args);
         case "confirm" -> this.handleCasusConfirm(sender);
         case "list" -> this.handleCasusList(sender, args);
         case "revoke" -> this.handleCasusRevoke(sender, args);
         default -> this.sendUsage(sender, "casus");
      }
   }

   private void handleCasusGrant(CommandSender sender, String[] args) {
      // /n admin casus grant <獲得国> against <対象国> <理由...> → 理由まで入れて最短7要素
      if (args.length < 7 || !args[4].equalsIgnoreCase("against")) {
         this.sendUsage(sender, "casus");
         sender.sendMessage(Component.text("against は省略できません（どちらへ宣戦できるようになるのかを明示するため）。", NamedTextColor.RED));
         return;
      }

      Nation holder = this.resolveNation(sender, args[3]);
      if (holder == null) {
         return;
      }

      Nation target = this.resolveNation(sender, args[5]);
      if (target == null) {
         return;
      }

      if (holder.getId() == target.getId()) {
         sender.sendMessage(Component.text("獲得する国と対象国が同じです。", NamedTextColor.RED));
         return;
      }

      String reason = String.join(" ", Arrays.asList(args).subList(6, args.length));
      this.pendingCasusGrants.put(
         sender.getName(),
         new AdminCommand.PendingCasusGrant(holder.getId(), holder.getName(), target.getId(), target.getName(), reason, System.currentTimeMillis())
      );
      sender.sendMessage(Component.text("=== 開戦事由の付与の確認 ===", NamedTextColor.GOLD));
      sender.sendMessage(
         Component.text(" 「" + holder.getName() + "」が「" + target.getName() + "」へ宣戦できるようになります。", NamedTextColor.YELLOW)
      );
      sender.sendMessage(Component.text(" 理由: " + reason, NamedTextColor.WHITE));
      sender.sendMessage(Component.text(" 事由による宣戦は相手が拒否できません。向きをよく確認してください。", NamedTextColor.RED));
      sender.sendMessage(Component.text(" 実行するには30秒以内に: /n admin casus confirm", NamedTextColor.GRAY));
   }

   private void handleCasusConfirm(CommandSender sender) {
      AdminCommand.PendingCasusGrant pending = this.pendingCasusGrants.remove(sender.getName());
      if (pending == null || System.currentTimeMillis() - pending.createdAtMillis() > CASUS_CONFIRM_WINDOW_MILLIS) {
         sender.sendMessage(
            Component.text("確認待ちの付与がありません（30秒を過ぎた場合はもう一度 grant からやり直してください）。", NamedTextColor.RED)
         );
         return;
      }

      int casusId = this.casusBelliManager.grantByAdmin(sender, pending.holderNationId(), pending.targetNationId(), pending.reason());
      if (casusId <= 0) {
         sender.sendMessage(Component.text("開戦事由の付与に失敗しました。コンソールのログを確認してください。", NamedTextColor.RED));
         return;
      }

      CasusBelli casus = this.casusBelliManager.findById(casusId);
      String expires = casus != null ? casus.expiresAtDisplay() : "不明";
      sender.sendMessage(
         Component.text(
            "開戦事由 #" + casusId + " を付与しました:「" + pending.holderName() + "」→「" + pending.targetName() + "」（期限 " + expires + "）",
            NamedTextColor.GREEN
         )
      );
      this.plugin.getAdminAudit()
         .record(
            sender,
            "CASUS_GRANT",
            pending.holderNationId(),
            pending.holderName(),
            "id=" + casusId + " target=" + pending.targetNationId() + "(" + pending.targetName() + ") reason=" + pending.reason()
         );
   }

   private void handleCasusList(CommandSender sender, String[] args) {
      List<CasusBelli> list;
      String scope;
      if (args.length >= 4) {
         Nation n = this.resolveNation(sender, args[3]);
         if (n == null) {
            return;
         }

         list = this.casusBelliManager.listUsable(n.getId());
         scope = "国家「" + n.getName() + "」";
      } else {
         list = this.casusBelliManager.listAllUsable();
         scope = "全国家";
      }

      if (list.isEmpty()) {
         sender.sendMessage(Component.text(scope + " に使用可能な開戦事由はありません。", NamedTextColor.GRAY));
         return;
      }

      sender.sendMessage(Component.text("=== " + scope + " の開戦事由（未消費・期限内 " + list.size() + "件） ===", NamedTextColor.GOLD));

      for (CasusBelli casus : list) {
         sender.sendMessage(
            Component.text(
               " #" + casus.getId() + " " + this.nationLabel(casus.getHolderNationId()) + " → " + this.nationLabel(casus.getTargetNationId())
                  + " [" + casus.getType() + "] 期限 " + casus.expiresAtDisplay(),
               NamedTextColor.GRAY
            )
         );
      }
   }

   private void handleCasusRevoke(CommandSender sender, String[] args) {
      if (args.length < 4) {
         this.sendUsage(sender, "casus");
         return;
      }

      int casusId;
      try {
         casusId = Integer.parseInt(args[3]);
      } catch (NumberFormatException e) {
         sender.sendMessage(Component.text("事由 ID は整数で指定してください: " + args[3], NamedTextColor.RED));
         return;
      }

      // 監査に「何を剥奪したか」を残すため、消す前に読む。
      CasusBelli casus = this.casusBelliManager.findById(casusId);
      if (!this.casusBelliManager.revoke(sender, casusId)) {
         sender.sendMessage(
            Component.text("剥奪できませんでした。未消費・期限内の事由だけが対象です（/n admin casus list で確認）。", NamedTextColor.RED)
         );
         return;
      }

      String holderLabel = casus != null ? this.nationLabel(casus.getHolderNationId()) : "不明";
      String targetLabel = casus != null ? this.nationLabel(casus.getTargetNationId()) : "不明";
      sender.sendMessage(Component.text("開戦事由 #" + casusId + "（" + holderLabel + " → " + targetLabel + "）を剥奪しました。", NamedTextColor.GREEN));
      this.plugin.getAdminAudit()
         .record(
            sender,
            "CASUS_REVOKE",
            casus != null ? casus.getHolderNationId() : 0,
            casus != null ? this.nationLabel(casus.getHolderNationId()) : null,
            "id=" + casusId + " target=" + targetLabel + " type=" + (casus != null ? casus.getType() : "?")
         );
   }

   /** 国 ID を表示用の名前にする。この鯖のキャッシュに無い国は ID のまま出す。 */
   private String nationLabel(int nationId) {
      Nation n = this.plugin.getNationManager().getNation(nationId);
      return n != null ? n.getName() : "ID:" + nationId;
   }

   private void handleDisband(CommandSender sender, String[] args) {
      if (args.length < 3) {
         this.sendUsage(sender, "disband");
         return;
      }

      Nation n = this.resolveNation(sender, args[2]);
      if (n == null) {
         return;
      }

      Nation fresh = this.plugin.getNationManager().reloadNation(n.getId());
      if (fresh == null) {
         sender.sendMessage(Component.text("国家「" + n.getName() + "」は既に解散しています（DB に行がありません）。", NamedTextColor.RED));
         return;
      }

      int members = this.plugin.getNationManager().getMemberCount(fresh.getId());
      int chunks = this.plugin.getTerritoryManager().getChunkCount(fresh.getId());
      int colonies = this.plugin.getNationManager().getColonies(fresh.getId()).size();
      String summary = "Lv." + fresh.getLevel() + " / 国庫 " + this.yen(fresh.getBalance()) + " / 借金 " + this.yen(fresh.getDebt())
         + " / 国民 " + members + "名 / 領土 " + chunks + "チャンク / 属領 " + colonies + "国";

      if (args.length >= 5 && args[3].equalsIgnoreCase("confirm")) {
         // 打ち間違いで別の国を消さないよう、国名を2回打たせて完全一致だけ通す。
         if (!args[4].equals(args[2])) {
            sender.sendMessage(
               Component.text("確認用の国名が一致しません（" + args[2] + " / " + args[4] + "）。同じ国名を2回入力してください。", NamedTextColor.RED)
            );
            return;
         }

         String error = this.plugin.getNationManager().adminDisband(sender, fresh.getId());
         if (error != null) {
            sender.sendMessage(Component.text(error, NamedTextColor.RED));
            return;
         }

         sender.sendMessage(Component.text("国家「" + fresh.getName() + "」を強制解散しました。", NamedTextColor.GREEN));
         this.plugin.getAdminAudit().record(sender, "DISBAND", fresh.getId(), fresh.getName(), summary);
         return;
      }

      // 1回目は影響を見せるだけ。ここでは絶対に消さない（設計書）。
      sender.sendMessage(Component.text("=== 強制解散の確認: 国家「" + fresh.getName() + "」(ID: " + fresh.getId() + ") ===", NamedTextColor.GOLD));
      sender.sendMessage(Component.text(" " + summary, NamedTextColor.WHITE));
      sender.sendMessage(Component.text(" 領土は解放され、国民は無所属になり、属領は独立扱いになります。", NamedTextColor.YELLOW));
      sender.sendMessage(Component.text(" この操作は元に戻せません。実行前に必ず mysqldump を取ってください。", NamedTextColor.RED));
      sender.sendMessage(
         Component.text(" 実行するには: /n admin disband " + fresh.getName() + " confirm " + fresh.getName(), NamedTextColor.GRAY)
      );
   }

   /**
    * {@code /n admin war ...} — 戦争の緊急停止・強制終了・巻き戻し（確定版 §5-9）。
    * 開戦事由の付与（{@link #handleCasus}）とは独立したサブコマンド。
    */
   private void handleWar(CommandSender sender, String[] args) {
      String op = args.length >= 3 ? args[2].toLowerCase() : "";
      switch (op) {
         case "freeze" -> this.handleWarFreeze(sender, args);
         case "forceend" -> this.handleWarForceEnd(sender, args);
         case "rollback" -> this.handleWarRollback(sender, args);
         case "revert-territory" -> this.handleWarRevertTerritory(sender, args);
         case "flags" -> this.handleWarFlags(sender);
         default -> this.sendUsage(sender, "war");
      }
   }

   /**
    * {@code /n admin war freeze <on|off> <理由...>} — このサーバーの戦争進行を緊急停止する。
    * 効くのはこのサーバーだけ（war-freeze.yml。{@link com.example.nationsystem.managers.WarGuardManager} 参照）。
    */
   private void handleWarFreeze(CommandSender sender, String[] args) {
      if (args.length < 5 || !args[3].equalsIgnoreCase("on") && !args[3].equalsIgnoreCase("off")) {
         this.sendUsage(sender, "war");
         sender.sendMessage(Component.text("理由は省略できません（監査ログに残すため）。", NamedTextColor.RED));
         return;
      }

      boolean on = args[3].equalsIgnoreCase("on");
      String reason = String.join(" ", Arrays.asList(args).subList(4, args.length));
      String error = this.plugin.getWarGuardManager().setFrozen(sender, on, reason);
      if (error != null) {
         sender.sendMessage(Component.text(error, NamedTextColor.RED));
         return;
      }

      if (on) {
         sender.sendMessage(Component.text("このサーバーの戦争進行を緊急停止しました（新規宣戦・受諾・コアヒット・旗進行を拒否）。", NamedTextColor.GREEN));
      } else {
         sender.sendMessage(Component.text("このサーバーの戦争の緊急停止を解除しました。", NamedTextColor.GREEN));
      }

      // freeze はサーバーごとの状態。言わないと3台まとめて止まったと誤解される。
      sender.sendMessage(
         Component.text("※この停止はこのサーバーにだけ効きます。hub / main / sigen それぞれで実行が必要です。", NamedTextColor.YELLOW)
      );
      this.plugin.getAdminAudit().record(sender, "WAR_FREEZE", 0, null, (on ? "on" : "off") + " reason=" + reason);
   }

   /**
    * {@code /n admin war forceend <国名> <rollback|keep>} — 強制終了と後始末をひと続きで行う。
    * 建築復元をどうするか（rollback=即復元 / keep=復元予約を破棄）を必ず指定させる。
    */
   private void handleWarForceEnd(CommandSender sender, String[] args) {
      if (args.length < 5) {
         this.sendUsage(sender, "war");
         sender.sendMessage(Component.text("rollback（建築を即復元）か keep（復元しない）の指定は省略できません。", NamedTextColor.RED));
         return;
      }

      String mode = args[4].toLowerCase();
      if (!mode.equals("rollback") && !mode.equals("keep")) {
         this.sendUsage(sender, "war");
         return;
      }

      Nation n = this.resolveNation(sender, args[3]);
      if (n == null) {
         return;
      }

      War war = this.plugin.getWarManager().getWarAsMember(n.getId());
      if (war == null) {
         sender.sendMessage(Component.text("国家「" + n.getName() + "」は現在戦争していません。", NamedTextColor.RED));
         return;
      }

      if (!war.isDbBacked()) {
         // 旧フロー（メモリのみ）の戦争には復元予約が無い。強制終了だけ行う。
         this.plugin.getWarManager().forceEndWar(sender, n.getName());
         sender.sendMessage(Component.text("旧フローの戦争のため、rollback / keep の指定は適用されません（復元対象がありません）。", NamedTextColor.YELLOW));
         this.plugin.getAdminAudit().record(sender, "WAR_FORCEEND", n.getId(), n.getName(), "war=0(legacy) mode=" + mode);
         return;
      }

      final int warId = war.getId();
      this.plugin.getWarManager().forceEndWar(sender, n.getName());
      // forceEndWar は ENDED への遷移を非同期で取りにいく。復元側が「終戦済み」を前提に
      // 動けるよう、3秒（他サーバーのポーリング1回ぶんの余裕）置いてから呼ぶ。
      if (mode.equals("rollback")) {
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> this.plugin.getWarRestoreManager().executePending(warId, sender), 60L);
         sender.sendMessage(Component.text("戦争 #" + warId + " の建築復元を3秒後に実行します。", NamedTextColor.GREEN));
      } else {
         Bukkit.getScheduler().runTaskLater(this.plugin, () -> this.plugin.getWarRestoreManager().discard(warId, sender), 60L);
         sender.sendMessage(Component.text("戦争 #" + warId + " の復元予約を3秒後に破棄します（建築は現状のまま）。", NamedTextColor.GREEN));
      }

      this.plugin.getAdminAudit().record(sender, "WAR_FORCEEND", n.getId(), n.getName(), "war=" + warId + " mode=" + mode);
   }

   /**
    * {@code /n admin war rollback <warId>} — 復元予約を warId 指定で直接実行する。
    * 再起動でリカバリされなかった予約を手で流すための入口。
    */
   private void handleWarRollback(CommandSender sender, String[] args) {
      Integer warId = this.parseWarId(sender, args);
      if (warId == null) {
         return;
      }

      this.plugin.getWarRestoreManager().executePending(warId, sender);
      this.plugin.getAdminAudit().record(sender, "WAR_ROLLBACK", 0, null, "war=" + warId);
   }

   /**
    * {@code /n admin war revert-territory <warId>} — その戦争の TERRITORY_TRANSFER を
    * {@code {war_events}} から逆適用し、領土を移転前の国へ戻す。
    *
    * <p>戦後に所有が変わっていたチャンク（勝者が手放した・第三国が領有した等）はスキップして
    * 件数だけ報告する。同一チャンクが複数回移転していた場合は最新の1件だけを見る。
    * 領土キャッシュの書き換えはこのサーバーだけなので、他の2台では {@code /n admin resync} が要る。
    */
   private void handleWarRevertTerritory(CommandSender sender, String[] args) {
      Integer warId = this.parseWarId(sender, args);
      if (warId == null) {
         return;
      }

      // 管理コマンドなので同期読みでよい（他の admin サブと同じ流儀）
      List<String[]> events = this.plugin.getWarManager().getEventLog().findByWar(warId);
      int reverted = 0;
      int skippedChanged = 0;
      int skippedParse = 0;
      Set<String> seen = new HashSet<>();

      // 新しい順にたどり、チャンクごとに最後の移転だけを逆適用する
      for (int i = events.size() - 1; i >= 0; i--) {
         String[] row = events.get(i);
         if (!"TERRITORY_TRANSFER".equals(row[2])) {
            continue;
         }

         String detail = row[4];
         String world = extractJsonString(detail, "world");
         Integer cx = extractJsonInt(detail, "cx", "chunk_x");
         Integer cz = extractJsonInt(detail, "cz", "chunk_z");
         Integer from = extractJsonInt(detail, "from", "from_nation", "prev_nation_id");
         Integer to = extractJsonInt(detail, "to", "to_nation", "new_nation_id");
         if (world == null || cx == null || cz == null || from == null || to == null) {
            skippedParse++;
            continue;
         }

         if (!seen.add(world + "," + cx + "," + cz)) {
            continue;
         }

         Integer current = this.plugin.getTerritoryManager().getNationAt(world, cx, cz);
         if (current == null || current.intValue() != to.intValue()) {
            // 戦後に所有が変わっている。黙って戻すと現所有者の土地を消すことになるので触らない。
            skippedChanged++;
            continue;
         }

         if (!this.plugin.getTerritoryManager().unclaimChunk(to, world, cx, cz)) {
            skippedChanged++;
            continue;
         }

         this.plugin.getTerritoryManager().claimChunk(from, world, cx, cz);
         reverted++;
      }

      if (reverted == 0 && skippedChanged == 0 && skippedParse == 0) {
         sender.sendMessage(Component.text("戦争 #" + warId + " に TERRITORY_TRANSFER の記録はありません。", NamedTextColor.YELLOW));
         return;
      }

      sender.sendMessage(
         Component.text(
            "戦争 #" + warId + " の領土移転を逆適用しました: 戻した " + reverted + "件 / 所有が変わっていてスキップ " + skippedChanged
               + "件 / 記録を解析できずスキップ " + skippedParse + "件",
            NamedTextColor.GREEN
         )
      );
      sender.sendMessage(
         Component.text("※他の2台の領土キャッシュは古いままです。hub / main / sigen の残りで /n admin resync を実行してください。", NamedTextColor.YELLOW)
      );
      this.plugin.getAdminAudit()
         .record(sender, "WAR_REVERT_TERRITORY", 0, null, "war=" + warId + " reverted=" + reverted + " skippedChanged=" + skippedChanged + " skippedParse=" + skippedParse);
   }

   /** {@code /n admin war flags} — features.war-* 7フラグの、このサーバーの実効値を表示する。 */
   private void handleWarFlags(CommandSender sender) {
      List<String> keys = List.of(
         "features.war-logging",
         "features.war-justification",
         "features.war-rules-gui",
         "features.war-occupation",
         "features.war-protection-break",
         "features.war-auto-rollback",
         "features.war-pvp-override"
      );
      String server = this.plugin.getWarManager().getEventLog().serverName();
      sender.sendMessage(Component.text("=== 戦争フラグ（server-name: " + server + " の実効値） ===", NamedTextColor.GOLD));
      StringBuilder joined = new StringBuilder("server=" + server);

      for (String key : keys) {
         String value = this.plugin.getConfigManager().getEffective(key);
         sender.sendMessage(Component.text(" " + key + " = " + value, NamedTextColor.GRAY));
         joined.append(' ').append(key.substring("features.".length())).append('=').append(value);
      }

      boolean frozen = this.plugin.getWarGuardManager().isFrozen();
      sender.sendMessage(
         Component.text(
            " freeze = " + frozen + (frozen ? "（理由: " + this.plugin.getWarGuardManager().getFreezeReason() + "）" : ""),
            frozen ? NamedTextColor.RED : NamedTextColor.GRAY
         )
      );
      sender.sendMessage(Component.text("※3台の突き合わせは hub / main / sigen それぞれでこのコマンドを実行してください。", NamedTextColor.YELLOW));
      joined.append(" freeze=").append(frozen);
      this.plugin.getAdminAudit().record(sender, "WAR_FLAGS", 0, null, joined.toString());
   }

   /**
    * {@code /n admin war rollback|revert-territory <warId>} の warId を読む。
    *
    * @return 受理できなければ null（メッセージは送信済み）
    */
   private Integer parseWarId(CommandSender sender, String[] args) {
      if (args.length < 4) {
         this.sendUsage(sender, "war");
         return null;
      }

      try {
         int warId = Integer.parseInt(args[3]);
         if (warId <= 0) {
            sender.sendMessage(Component.text("warId は 1 以上で指定してください: " + args[3], NamedTextColor.RED));
            return null;
         }

         return warId;
      } catch (NumberFormatException e) {
         sender.sendMessage(Component.text("warId は整数で指定してください: " + args[3], NamedTextColor.RED));
         return null;
      }
   }

   /** war_events の detail（手組み JSON）から文字列値を1つ取り出す。無ければ null。 */
   private static String extractJsonString(String json, String key) {
      if (json == null) {
         return null;
      }

      Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
      return m.find() ? m.group(1) : null;
   }

   /** war_events の detail から整数値を1つ取り出す。キーは別名込みで先勝ち。無ければ null。 */
   private static Integer extractJsonInt(String json, String... keys) {
      if (json == null) {
         return null;
      }

      for (String key : keys) {
         Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?\\d+)").matcher(json);
         if (m.find()) {
            try {
               return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
            }
         }
      }

      return null;
   }

   /**
    * タブ補完。{@code args[0]} は "admin"。サブコマンド名は権限を持つものだけ出す。
    */
   public List<String> complete(CommandSender sender, String[] args) {
      if (args.length == 2) {
         List<String> out = new ArrayList<>();
         String prefix = args[1].toLowerCase();

         for (Map.Entry<String, String> e : NODE_BY_SUB.entrySet()) {
            if (e.getKey().startsWith(prefix) && sender.hasPermission("nation.admin." + e.getValue())) {
               out.add(e.getKey());
            }
         }

         return out;
      }

      String sub = args[1].toLowerCase();
      String node = NODE_BY_SUB.get(sub);
      if (node == null || !sender.hasPermission("nation.admin." + node)) {
         return new ArrayList<>();
      }

      if (args.length == 3) {
         return switch (sub) {
            case "info", "tp", "nexus", "setlevel", "setleader", "role", "disband" -> this.nationNames(args[2]);
            case "treasury" -> this.filterPrefix(List.of("give", "take", "set"), args[2]);
            case "debt" -> this.filterPrefix(List.of("set"), args[2]);
            case "member" -> this.filterPrefix(List.of("remove"), args[2]);
            case "config" -> this.filterPrefix(List.of("list", "get", "set"), args[2]);
            case "casus" -> this.filterPrefix(List.of("grant", "confirm", "list", "revoke"), args[2]);
            case "war" -> this.filterPrefix(List.of("freeze", "forceend", "rollback", "revert-territory", "flags"), args[2]);
            default -> new ArrayList<String>();
         };
      }

      if (args.length == 4) {
         return switch (sub) {
            case "treasury", "debt" -> this.nationNames(args[3]);
            case "setleader", "member" -> this.playerNames(args[3]);
            case "config" -> args[2].equalsIgnoreCase("get") || args[2].equalsIgnoreCase("set")
               ? this.filterPrefix(this.plugin.getConfigManager().listKeys(), args[3])
               : new ArrayList<String>();
            case "role" -> this.filterPrefix(List.of("list", "sweep"), args[3]);
            case "casus" -> args[2].equalsIgnoreCase("grant") || args[2].equalsIgnoreCase("list")
               ? this.nationNames(args[3])
               : new ArrayList<String>();
            case "war" -> switch (args[2].toLowerCase()) {
               case "freeze" -> this.filterPrefix(List.of("on", "off"), args[3]);
               case "forceend" -> this.nationNames(args[3]);
               default -> new ArrayList<String>();
            };
            case "disband" -> this.filterPrefix(List.of("confirm"), args[3]);
            default -> new ArrayList<String>();
         };
      }

      if (args.length == 5 && sub.equals("disband") && args[3].equalsIgnoreCase("confirm")) {
         // 確認用の国名。1つ目に打った名前をそのまま出す。
         return this.filterPrefix(List.of(args[2]), args[4]);
      }

      if (args.length == 5 && sub.equals("war") && args[2].equalsIgnoreCase("forceend")) {
         return this.filterPrefix(List.of("rollback", "keep"), args[4]);
      }

      if (sub.equals("casus") && args[2].equalsIgnoreCase("grant")) {
         if (args.length == 5) {
            return this.filterPrefix(List.of("against"), args[4]);
         }

         if (args.length == 6) {
            return this.nationNames(args[5]);
         }
      }

      return new ArrayList<>();
   }

   /**
    * 国名から Nation を引く。見つからなければ部分一致の候補を添えて伝える。
    *
    * @return 見つからなければ null（メッセージは送信済み）
    */
   private Nation resolveNation(CommandSender sender, String name) {
      Optional<Nation> found = this.plugin.getNationManager().getNationByName(name);
      if (found.isPresent()) {
         return found.get();
      }

      List<String> candidates = new ArrayList<>();

      for (Nation n : this.plugin.getNationManager().getAllNations()) {
         if (n.getName().toLowerCase().contains(name.toLowerCase())) {
            candidates.add(n.getName());
         }
      }

      sender.sendMessage(
         Component.text(
            "国家「" + name + "」は見つかりません。" + (candidates.isEmpty() ? "" : " 候補: " + String.join(", ", candidates)),
            NamedTextColor.RED
         )
      );
      return null;
   }

   /**
    * 金額を読む。NaN / Infinity / 負は常に拒否（"NaN" は parseDouble を通るので明示チェック必須）。
    *
    * @param allowZero set 系は 0円（リセット）を許す。give / take は正のみ
    * @return 受理できなければ null（メッセージは送信済み）
    */
   private Double parseAmount(CommandSender sender, String raw, boolean allowZero) {
      double value;
      try {
         value = Double.parseDouble(raw);
      } catch (NumberFormatException e) {
         sender.sendMessage(Component.text("金額は数値で指定してください: " + raw, NamedTextColor.RED));
         return null;
      }

      if (!Double.isFinite(value) || value < 0.0 || (value == 0.0 && !allowZero)) {
         sender.sendMessage(Component.text("金額は" + (allowZero ? " 0 以上" : "正") + "の数値で指定してください: " + raw, NamedTextColor.RED));
         return null;
      }

      return value;
   }

   private void sendUsage(CommandSender sender, String sub) {
      sender.sendMessage(Component.text("使い方: " + USAGE_BY_SUB.get(sub), NamedTextColor.RED));
   }

   private String yen(double value) {
      return String.format("%,.0f", value) + "円";
   }

   private List<String> nationNames(String prefix) {
      List<String> names = new ArrayList<>();

      for (Nation n : this.plugin.getNationManager().getAllNations()) {
         if (n.getName().toLowerCase().startsWith(prefix.toLowerCase())) {
            names.add(n.getName());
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

   /** casus grant の確認待ち1件。国名は表示用に grant 時点のものを持ち回る。 */
   private static record PendingCasusGrant(
      int holderNationId, String holderName, int targetNationId, String targetName, String reason, long createdAtMillis
   ) {
   }
}
