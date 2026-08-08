package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.bukkit.command.CommandSender;

/**
 * 管理操作（/n admin）の監査ログ。
 *
 * <p>DB スキーマを増やさないための設計（2026-08-07 設計書参照）。3台共有の MySQL に
 * 新テーブルを足す代わりに、鯖ごとの {@code plugins/NationSystem/admin-audit.log} への
 * 追記とコンソール出力だけで記録する。国単位の履歴は既存の nation_logs（LogManager）が
 * 別途受け持つ。
 */
public class AdminAudit {
   private final NationPlugin plugin;
   private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

   public AdminAudit(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * 管理操作を admin-audit.log とコンソールに記録する。
    *
    * <p>書式: {@code 2026-08-07T12:34:56 | actor | ACTION | nation=37(name) | detail...}
    *
    * <p>書き込みは同期（メインスレッド）で行う。対象は頻度の低い管理コマンドだけで、
    * 1行の追記に非同期化のコストを掛ける意味がないため。逆に非同期にすると
    * 強制削除のような操作で「実行されたのにログが書かれる前に落ちた」が起こりうる。
    *
    * @param actor      実行者（コンソール可）
    * @param action     操作名。RESYNC / TREASURY_SET / DISBAND など大文字で
    * @param nationId   対象の国ID。国に紐づかない操作（config set 等）は 0
    * @param nationName 対象の国名。無ければ null 可
    * @param detail     変更前後の値など。無ければ null 可
    */
   public void record(CommandSender actor, String action, int nationId, String nationName, String detail) {
      String line = LocalDateTime.now().format(this.formatter)
         + " | " + actor.getName()
         + " | " + action
         + " | nation=" + nationId + "(" + (nationName == null ? "-" : nationName) + ")"
         + " | " + (detail == null ? "" : detail);

      // コンソールにも同じ内容を出す（ログファイルを開かなくても latest.log で追える）
      this.plugin.getLogger().info("[監査] " + line);

      File file = new File(this.plugin.getDataFolder(), "admin-audit.log");

      try {
         // データフォルダは onEnable の saveDefaultConfig で出来ているはずだが、念のため
         file.getParentFile().mkdirs();

         try (
            Writer writer = Files.newBufferedWriter(
               file.toPath(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
         ) {
            writer.write(line);
            writer.write(System.lineSeparator());
         }
      } catch (IOException e) {
         // コンソールには出ているので操作の痕跡自体は残る。ファイル側の失敗は警告に留める
         this.plugin.getLogger().warning("admin-audit.log への記録に失敗しました: " + e.getMessage());
      }
   }
}
