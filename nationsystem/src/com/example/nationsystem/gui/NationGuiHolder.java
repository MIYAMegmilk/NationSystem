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
   private Inventory inventory;

   public void setInventory(Inventory inventory) {
      this.inventory = inventory;
   }

   @NotNull
   @Override
   public Inventory getInventory() {
      return this.inventory;
   }
}
