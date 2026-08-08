package com.example.nationsystem.models;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * 開戦事由（casus belli）1件。{@code {casus_belli}} の1行に対応する読み取り専用の入れ物。
 *
 * <p>状態の正は常に DB。ここに setter を置かないのは、消費（consumed_war_id の書き込み）が
 * 「条件付き UPDATE の影響行数=1」でしか成立しないため。書き換えたいときは
 * {@link com.example.nationsystem.managers.CasusBelliManager} を通すこと。
 *
 * <h2>日時の書式</h2>
 * <p>{@link #getCreatedAt()} / {@link #getExpiresAt()} は {@code LocalDateTime.toString()} と同じ
 * ISO-8601 文字列（nations の created_at と同じ流儀）。桁は上位（年）から並ぶので
 * 文字列比較がそのまま時刻の大小になる（秒が0だと {@code 2026-08-08T21:00} のように
 * 短くなるが、短い方は長い方の接頭辞なので順序は崩れない）。
 */
public class CasusBelli {
   private final int id;
   private final int holderNationId;
   private final int targetNationId;
   private final CasusBelli.Type type;
   private final UUID killerUuid;
   private final UUID victimUuid;
   private final String createdAt;
   private final String expiresAt;
   private final Integer consumedWarId;

   public CasusBelli(
      int id,
      int holderNationId,
      int targetNationId,
      CasusBelli.Type type,
      UUID killerUuid,
      UUID victimUuid,
      String createdAt,
      String expiresAt,
      Integer consumedWarId
   ) {
      this.id = id;
      this.holderNationId = holderNationId;
      this.targetNationId = targetNationId;
      this.type = type;
      this.killerUuid = killerUuid;
      this.victimUuid = victimUuid;
      this.createdAt = createdAt;
      this.expiresAt = expiresAt;
      this.consumedWarId = consumedWarId;
   }

   public int getId() {
      return this.id;
   }

   /** この事由を持っている（＝宣戦できる側の）国の ID。 */
   public int getHolderNationId() {
      return this.holderNationId;
   }

   /** この事由で宣戦できる相手国の ID。 */
   public int getTargetNationId() {
      return this.targetNationId;
   }

   public CasusBelli.Type getType() {
      return this.type;
   }

   /** PK の加害者。ADMIN 付与では null。 */
   public UUID getKillerUuid() {
      return this.killerUuid;
   }

   /** PK の被害者。ADMIN 付与では null。 */
   public UUID getVictimUuid() {
      return this.victimUuid;
   }

   public String getCreatedAt() {
      return this.createdAt;
   }

   public String getExpiresAt() {
      return this.expiresAt;
   }

   /** 消費済みならその戦争 ID。未消費なら null。 */
   public Integer getConsumedWarId() {
      return this.consumedWarId;
   }

   public boolean isConsumed() {
      return this.consumedWarId != null;
   }

   /**
    * 期限を表示用（例: {@code 2026-09-07 21:00}）に整える。
    * DB の値が壊れていて読めないときは生の文字列をそのまま返す（表示用途なので落とさない）。
    */
   public String expiresAtDisplay() {
      if (this.expiresAt == null) {
         return "不明";
      }

      try {
         return LocalDateTime.parse(this.expiresAt).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
      } catch (DateTimeParseException e) {
         return this.expiresAt;
      }
   }

   /** 事由の出どころ。 */
   public static enum Type {
      /** 他国民による自国民 PK。 */
      PK,
      /** 管理者による手動付与。 */
      ADMIN;
   }
}
