package com.example.nationsystem.models;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;

/**
 * 承諾待ちの宣戦提案。{@code {war_proposals}} の1行に対応する読み取り専用の入れ物。
 *
 * <p>状態の正は常に DB。承諾・拒否・期限切れは
 * 「{@code status='PENDING'} からの条件付き UPDATE の影響行数=1」を勝ち取った
 * サーバーだけが副作用（開戦・返金・通知）を実行する。ここに setter は置かない。
 *
 * <p>{@link #casusBelliId()} が入っていれば事由による一方的宣戦だが、現行の実装では
 * 事由戦は提案を経由せず {@code WarManager.declareWithCasus} で直接 {@code {wars}} に入るため、
 * この列は将来の拡張用。承諾フローの提案では常に null。
 *
 * @param id            提案 ID
 * @param attackerId    宣戦した側の国 ID
 * @param defenderId    宣戦された側の国 ID
 * @param rules         宣戦時に指定されたルール（承諾するとこのまま {@code {wars}} へスナップショットされる）
 * @param casusBelliId  開戦事由 ID。承諾フローでは null
 * @param status        PENDING / ACCEPTED / REFUSED / EXPIRED / CANCELLED
 * @param createdAt     作成日時（{@code LocalDateTime.toString()} 書式）
 * @param expiresAt     期限（同上）。期限切れの提案は費用を返金して EXPIRED にする
 */
public record WarProposal(
      int id,
      int attackerId,
      int defenderId,
      WarRules rules,
      Integer casusBelliId,
      String status,
      String createdAt,
      String expiresAt
) {
   public static final String STATUS_PENDING = "PENDING";
   public static final String STATUS_ACCEPTED = "ACCEPTED";
   public static final String STATUS_REFUSED = "REFUSED";
   public static final String STATUS_EXPIRED = "EXPIRED";
   public static final String STATUS_CANCELLED = "CANCELLED";

   // GUI 側（WarDeclareGui / 提案レビュー画面）は既存モデルに合わせた getXxx 形で参照する。
   // record の attackerId() 形と両方使えるよう、別名のアクセサを用意しておく。

   public int getAttackerNationId() {
      return this.attackerId;
   }

   public int getDefenderNationId() {
      return this.defenderId;
   }

   public WarRules getRules() {
      return this.rules;
   }

   public String getExpiresAt() {
      return this.expiresAt;
   }

   /** 期限が過ぎているか。期限の値が壊れて読めないときは安全側（期限切れ扱い）に倒す。 */
   public boolean isExpired(LocalDateTime now) {
      if (this.expiresAt == null) {
         return true;
      }

      try {
         return now.isAfter(LocalDateTime.parse(this.expiresAt));
      } catch (DateTimeParseException e) {
         return true;
      }
   }
}
