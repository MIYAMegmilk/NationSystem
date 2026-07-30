package com.example.nationsystem.models;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.bossbar.BossBar;

public class War {
   private final int id;
   private final int attackerId;
   private final int defenderId;
   private War.WarStatus status;
   private double attackerCoreHealth;
   private double defenderCoreHealth;
   private final double maxHealth;
   private final long startTime;
   private final List<Integer> attackerHelpers = new ArrayList<>();
   private final List<Integer> defenderHelpers = new ArrayList<>();
   private BossBar prepBossBar;
   private BossBar attackerOwnBar;
   private BossBar attackerEnemyBar;
   private BossBar defenderOwnBar;
   private BossBar defenderEnemyBar;

   public War(int id, int attackerId, int defenderId, double initialHealth) {
      this.id = id;
      this.attackerId = attackerId;
      this.defenderId = defenderId;
      this.status = War.WarStatus.PREPARING;
      this.attackerCoreHealth = initialHealth;
      this.defenderCoreHealth = initialHealth;
      this.maxHealth = initialHealth;
      this.startTime = System.currentTimeMillis();
   }

   public int getId() {
      return this.id;
   }

   public int getAttackerId() {
      return this.attackerId;
   }

   public int getDefenderId() {
      return this.defenderId;
   }

   public War.WarStatus getStatus() {
      return this.status;
   }

   public void setStatus(War.WarStatus status) {
      this.status = status;
   }

   public long getStartTime() {
      return this.startTime;
   }

   public double getMaxHealth() {
      return this.maxHealth;
   }

   public double getAttackerCoreHealth() {
      return this.attackerCoreHealth;
   }

   public void setAttackerCoreHealth(double attackerCoreHealth) {
      this.attackerCoreHealth = attackerCoreHealth;
   }

   public double getDefenderCoreHealth() {
      return this.defenderCoreHealth;
   }

   public void setDefenderCoreHealth(double defenderCoreHealth) {
      this.defenderCoreHealth = defenderCoreHealth;
   }

   public List<Integer> getAttackerHelpers() {
      return this.attackerHelpers;
   }

   public List<Integer> getDefenderHelpers() {
      return this.defenderHelpers;
   }

   public BossBar getPrepBossBar() {
      return this.prepBossBar;
   }

   public void setPrepBossBar(BossBar p) {
      this.prepBossBar = p;
   }

   public BossBar getAttackerOwnBar() {
      return this.attackerOwnBar;
   }

   public void setAttackerOwnBar(BossBar b) {
      this.attackerOwnBar = b;
   }

   public BossBar getAttackerEnemyBar() {
      return this.attackerEnemyBar;
   }

   public void setAttackerEnemyBar(BossBar b) {
      this.attackerEnemyBar = b;
   }

   public BossBar getDefenderOwnBar() {
      return this.defenderOwnBar;
   }

   public void setDefenderOwnBar(BossBar b) {
      this.defenderOwnBar = b;
   }

   public BossBar getDefenderEnemyBar() {
      return this.defenderEnemyBar;
   }

   public void setDefenderEnemyBar(BossBar b) {
      this.defenderEnemyBar = b;
   }

   public static enum WarStatus {
      PREPARING,
      ACTIVE,
      ENDED;
   }
}
