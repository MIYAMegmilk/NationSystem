package com.example.nationsystem.models;

import java.util.ArrayList;
import java.util.List;

public class Alliance {
   private final int id;
   private final String name;
   private final int leaderNationId;
   private final List<Integer> memberNationIds;

   public Alliance(int id, String name, int leaderNationId) {
      this.id = id;
      this.name = name;
      this.leaderNationId = leaderNationId;
      this.memberNationIds = new ArrayList<>();
   }

   public int getId() {
      return this.id;
   }

   public String getName() {
      return this.name;
   }

   public int getLeaderNationId() {
      return this.leaderNationId;
   }

   public List<Integer> getMemberNationIds() {
      return this.memberNationIds;
   }

   public void addMember(int nationId) {
      if (!this.memberNationIds.contains(nationId)) {
         this.memberNationIds.add(nationId);
      }
   }

   public void removeMember(int nationId) {
      this.memberNationIds.remove(Integer.valueOf(nationId));
   }
}
