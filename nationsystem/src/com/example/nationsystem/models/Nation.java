package com.example.nationsystem.models;

import java.time.LocalDateTime;
import java.util.UUID;
import org.bukkit.Location;

public class Nation {
   private final int id;
   private String name;
   private final UUID leaderUUID;
   private final LocalDateTime createdAt;
   private int level;
   private final Location coreLocation;
   private int parentNationId;
   private double balance;
   private double debt;
   private int warWins;
   private LocalDateTime colonizedAt;
   private LocalDateTime immuneUntil;
   private LocalDateTime capWarnSince;

   public Nation(
      int id,
      String name,
      UUID leaderUUID,
      LocalDateTime createdAt,
      int level,
      Location coreLocation,
      int parentNationId,
      double balance,
      double debt,
      int warWins,
      LocalDateTime colonizedAt,
      LocalDateTime immuneUntil,
      LocalDateTime capWarnSince
   ) {
      this.id = id;
      this.name = name;
      this.leaderUUID = leaderUUID;
      this.createdAt = createdAt;
      this.level = level;
      this.coreLocation = coreLocation;
      this.parentNationId = parentNationId;
      this.balance = balance;
      this.debt = debt;
      this.warWins = warWins;
      this.colonizedAt = colonizedAt;
      this.immuneUntil = immuneUntil;
      this.capWarnSince = capWarnSince;
   }

   public int getId() {
      return this.id;
   }

   public String getName() {
      return this.name;
   }

   public UUID getLeaderUUID() {
      return this.leaderUUID;
   }

   public LocalDateTime getCreatedAt() {
      return this.createdAt;
   }

   public int getLevel() {
      return this.level;
   }

   public void setLevel(int level) {
      this.level = level;
   }

   public Location getCoreLocation() {
      return this.coreLocation;
   }

   public int getParentNationId() {
      return this.parentNationId;
   }

   public void setParentNationId(int parentNationId) {
      this.parentNationId = parentNationId;
   }

   public double getBalance() {
      return this.balance;
   }

   public void setBalance(double balance) {
      this.balance = balance;
   }

   public double getDebt() {
      return this.debt;
   }

   public void setDebt(double debt) {
      this.debt = debt;
   }

   public int getWarWins() {
      return this.warWins;
   }

   public void setWarWins(int warWins) {
      this.warWins = warWins;
   }

   public LocalDateTime getColonizedAt() {
      return this.colonizedAt;
   }

   public void setColonizedAt(LocalDateTime colonizedAt) {
      this.colonizedAt = colonizedAt;
   }

   public LocalDateTime getImmuneUntil() {
      return this.immuneUntil;
   }

   public void setImmuneUntil(LocalDateTime immuneUntil) {
      this.immuneUntil = immuneUntil;
   }

   public LocalDateTime getCapWarnSince() {
      return this.capWarnSince;
   }

   public void setCapWarnSince(LocalDateTime capWarnSince) {
      this.capWarnSince = capWarnSince;
   }
}
