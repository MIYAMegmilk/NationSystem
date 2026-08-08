package com.example.nationsystem.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

/**
 * NationSystem が開いたGUIであることの目印。
 *
 * <p>以前はインベントリの表示名に特定の文字列が含まれるかどうかで自分たちのGUIを判定していたが、
 * 表示名はプレイヤーが金床でシャルカーボックス等に付けられるため、
 * 中身を自分で用意した偽のGUIを本物として処理させられた。
 * インベントリの holder は偽装できないので、判定はこのクラスで行う。
 */
public class NationGuiHolder implements InventoryHolder {
   /**
    * 画面の種別。
    *
    * <p>既存画面はすべて {@link #GENERIC} のままタイトル文字列で分岐しており、そこには手を入れない。
    * 管理者用画面とロール管理画面だけは、タイトル連鎖に足すと既存画面との contains 誤爆や
    * 「代表専用ボタンを非国民が押して無反応」の温床になるため、holder 側の種別で先に分岐させる。
    *
    * <p>値は末尾に足すこと。順序に依存した処理は無いが、既存の並びを動かす理由も無い。
    */
   public enum Screen {
      GENERIC,
      ADMIN_NATION,
      ROLE_LIST,
      ROLE_EDIT,
      ROLE_ASSIGN,
      ROLE_DELETE_CONFIRM,
      /** 宣戦布告の対象国を選ぶ画面。選んだ先は WAR_DECLARE_RULES に進む。 */
      WAR_TARGET_SELECT,
      /** 宣戦時のルール設定画面。targetNationId は宣戦の相手国。 */
      WAR_DECLARE_RULES,
      /** 防衛側代表が提案されたルールを確認して承諾/拒否する画面。targetNationId は自国。 */
      WAR_PROPOSAL_REVIEW
   }

   private Inventory inventory;
   private Screen screen = Screen.GENERIC;
   /** 管理者用画面が操作対象にしている国のID。開いた本人の所属とは無関係なので holder に持たせる。 */
   private int targetNationId = -1;
   /**
    * ロール管理画面が操作対象にしているロールのID。ロールを選ばない画面では -1。
    *
    * <p>名前ではなく ID を持つのは、画面を開いてから操作するまでの間に
    * 別の誰かがロール名を変えても、指す先がずれないようにするため。
    */
   private int targetRoleId = -1;

   public void setInventory(Inventory inventory) {
      this.inventory = inventory;
   }

   @NotNull
   @Override
   public Inventory getInventory() {
      return this.inventory;
   }

   public Screen getScreen() {
      return this.screen;
   }

   public void setScreen(Screen s) {
      this.screen = s;
   }

   public int getTargetNationId() {
      return this.targetNationId;
   }

   public void setTargetNationId(int id) {
      this.targetNationId = id;
   }

   public int getTargetRoleId() {
      return this.targetRoleId;
   }

   public void setTargetRoleId(int id) {
      this.targetRoleId = id;
   }
}
